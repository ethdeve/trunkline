/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.store.StoreManager;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 告警处理状态视图（v0.3.0 V0-2）。
 *
 * <p><b>为什么是「以审计 eventId 为键的状态视图」而不是流转 {@code SecurityAlert.resolved}</b>：
 * 告警落库对象不是 {@code SecurityAlert} DTO（该字段只被报告生成器使用），因此状态独立存在
 * {@code config_data} 的全局键 {@code security.alert-state} 里，与全局审计表同口径。</p>
 *
 * <p><b>并发与裁剪</b>：所有写走 {@link StoreManager#mutateConfig}（实例锁 + JPA 悲观行锁），
 * 每次写入后按 {@code at} 淘汰超过 30 天或超过 5000 条的旧条目，避免单行无限膨胀。</p>
 *
 * <p><b>审计隔离</b>：处理事件写 {@code SYSTEM_MAINTENANCE}（31 项白名单内，零迁移），
 * 绝不写 {@code SECURITY_ALERT}——后者是告警列表数据源，写入会污染列表与近 24h 计数。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public class AlertStateService {

    /** 全局精确键，必须同步登记 {@code GlobalConfigKeys.GLOBAL_EXACT}。 */
    static final String CONFIG_KEY = "security.alert-state";

    /** 状态值：已确认。 */
    public static final String STATUS_ACK = "ACK";
    /** 状态值：静默（至 until）。 */
    public static final String STATUS_MUTED = "MUTED";
    /** 状态值：已解决。 */
    public static final String STATUS_RESOLVED = "RESOLVED";
    /** 无状态时的默认显示值。 */
    public static final String STATUS_OPEN = "OPEN";

    private static final int MAX_ENTRIES = 5000;
    private static final long MAX_AGE_DAYS = 30;
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final String AUDIT_ACTION = "ALERT_HANDLED";
    private static final String EVENT_KIND = "ALERT_STATE_CHANGE";

    private final StoreManager storeManager;
    private final SecurityAuditService auditService;

    /**
     * 构造状态服务。
     *
     * @param storeManager 配置存储（读改写原子入口）
     * @param auditService 审计服务（处理留痕）
     */
    public AlertStateService(final StoreManager storeManager, final SecurityAuditService auditService) {
        this.storeManager = storeManager;
        this.auditService = auditService;
    }

    /**
     * 标记告警状态（原子写 + 审计留痕）。
     *
     * <p>审计失败只告警不影响状态写入主流程；{@code operator} 由调用方从认证主体取，
     * 不信任请求体自报。</p>
     *
     * @param eventId    审计事件 ID
     * @param status     ACK / MUTED / RESOLVED
     * @param operator   操作人
     * @param muteUntil  静默到期时间，非 MUTED 为 null
     * @return 写入完成信号
     */
    public Mono<Void> mark(final String eventId, final String status,
                           final String operator, final LocalDateTime muteUntil) {
        return Mono.fromCallable(() -> {
            final LocalDateTime now = LocalDateTime.now();
            storeManager.mutateConfig(CONFIG_KEY, current -> {
                final Map<String, Object> state = current == null
                        ? new LinkedHashMap<>() : new LinkedHashMap<>(current);
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("status", status);
                entry.put("until", muteUntil == null ? null : muteUntil.format(FORMATTER));
                entry.put("by", operator);
                entry.put("at", now.format(FORMATTER));
                state.put(eventId, entry);
                prune(state, now);
                return state;
            });
            return now;
        }).subscribeOn(Schedulers.boundedElastic())
                .flatMap(now -> recordHandling(eventId, status, operator, muteUntil, now))
                .then();
    }

    /**
     * 一次读取整张状态表，供告警列表 left-join（禁止逐条查询）。
     *
     * @return 状态表（永不为 null）
     */
    public Mono<Map<String, Object>> getAll() {
        return Mono.fromCallable(() -> {
            final Map<String, Object> config = storeManager.getConfig(CONFIG_KEY);
            return config == null ? Collections.<String, Object>emptyMap() : config;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 未 RESOLVED 且静默期已过的状态子集。
     *
     * @return 活跃状态表
     */
    public Mono<Map<String, Object>> listActive() {
        return getAll().map(state -> {
            final LocalDateTime now = LocalDateTime.now();
            final Map<String, Object> active = new LinkedHashMap<>();
            state.forEach((id, value) -> {
                if (isVisible(value, now)) {
                    active.put(id, value);
                }
            });
            return active;
        });
    }

    /**
     * 状态是否应出现在默认（未 includeHandled）列表里。
     *
     * <p>无状态、ACK、静默已到期都可见；RESOLVED 与静默未到期不可见。</p>
     *
     * @param state 条目值（eventId -&gt; state 的 value）
     * @param now   判定时刻
     * @return true = 默认可见
     */
    public static boolean isVisible(final Object state, final LocalDateTime now) {
        if (!(state instanceof Map<?, ?> entry)) {
            return true;
        }
        final String status = asString(entry.get("status"));
        if (STATUS_RESOLVED.equals(status)) {
            return false;
        }
        if (STATUS_MUTED.equals(status)) {
            final String until = asString(entry.get("until"));
            if (until != null && !until.isBlank()) {
                try {
                    return !LocalDateTime.parse(until, FORMATTER).isAfter(now);
                } catch (final DateTimeParseException e) {
                    return true;
                }
            }
        }
        return true;
    }

    /**
     * 取状态值用于展示；无状态返回 OPEN。
     *
     * @param state 条目值
     * @return 状态字符串
     */
    public static String statusOf(final Object state) {
        if (!(state instanceof Map<?, ?> entry)) {
            return STATUS_OPEN;
        }
        final String status = asString(entry.get("status"));
        return status == null || status.isBlank() ? STATUS_OPEN : status;
    }

    private Mono<Void> recordHandling(final String eventId, final String status,
                                      final String operator, final LocalDateTime muteUntil,
                                      final LocalDateTime now) {
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventKind", EVENT_KIND);
        data.put("eventId", eventId);
        data.put("status", status);
        data.put("operator", operator);
        data.put("muteUntil", muteUntil == null ? "" : muteUntil.format(FORMATTER));
        data.put("at", now.format(FORMATTER));

        final SecurityAuditEvent event = SecurityAuditEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(AuditEventType.SYSTEM_MAINTENANCE.name())
                .action(AUDIT_ACTION)
                .details("告警状态变更: " + status)
                .success(true)
                .timestamp(now)
                .additionalData(data)
                .build();

        return auditService.recordEvent(event)
                .onErrorResume(e -> {
                    log.warn("告警状态审计留痕失败（不影响状态写入）: eventId={}", eventId, e);
                    return Mono.empty();
                });
    }

    /** 淘汰 30 天前的条目，并把总数压到 MAX_ENTRIES 以内（按 at 升序淘汰最旧）。 */
    private static void prune(final Map<String, Object> state, final LocalDateTime now) {
        final LocalDateTime cutoff = now.minusDays(MAX_AGE_DAYS);
        state.entrySet().removeIf(entry -> {
            final String at = atOf(entry.getValue());
            if (at == null) {
                return true;
            }
            try {
                return LocalDateTime.parse(at, FORMATTER).isBefore(cutoff);
            } catch (final DateTimeParseException e) {
                return true;
            }
        });
        if (state.size() > MAX_ENTRIES) {
            final List<Map.Entry<String, Object>> sorted = new ArrayList<>(state.entrySet());
            sorted.sort(Comparator.comparing(entry -> String.valueOf(atOf(entry.getValue()))));
            final int excess = state.size() - MAX_ENTRIES;
            for (int i = 0; i < excess; i++) {
                state.remove(sorted.get(i).getKey());
            }
        }
    }

    private static String atOf(final Object value) {
        return value instanceof Map<?, ?> entry ? asString(entry.get("at")) : null;
    }

    private static String asString(final Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
