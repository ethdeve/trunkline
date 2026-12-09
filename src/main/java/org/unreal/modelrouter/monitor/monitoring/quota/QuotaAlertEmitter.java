/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.quota;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventQuery;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.monitor.monitoring.security.AlertStateService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 配额告警独立出口（OSS-配额告警闭环 QA-2，核心）。
 *
 * <p><b>为什么不复用 {@code SecurityAlertService.triggerAlert()}</b>：后者内部调
 * {@code securityMetrics.recordSecurityViolation(alertType, severity)}——配额告警记成
 * "安全违规"指标属口径污染；且其冷却键是 alertType 全局粒度，配额告警需要按对象粒度去重。
 * 因此本出口独立落 {@code SECURITY_ALERT} 审计行（告警中心 V0-1 的数据源），但<b>不调</b>
 * recordSecurityViolation。</p>
 *
 * <p><b>去重 / 冷却 / 静默联动</b>（§4.3）：</p>
 * <ol>
 *   <li>dedupKey = {@code quota:{targetType}:{tenant}:{targetId}:{window}:{metric}}，
 *       由调度器按对象归属构造（租户信息只隐含在此键，不做展示字段）；</li>
 *   <li>触发前抓最近 {@code cooldown×2} 小时的 SECURITY_ALERT（cap 1000，action 不透传仓储
 *       故内存过滤 dedupKey），冷却期内已有同键 → 跳过；</li>
 *   <li>同键最新一条的 eventId 在 {@link AlertStateService} 中 MUTED 未到期或 RESOLVED
 *       且本窗口周期未跨 → 跳过。</li>
 * </ol>
 *
 * <p><b>诚实边界</b>（§7）：告警是快照，冷却期内不刷新已发告警的用量数字；去重内存过滤
 * cap 1000，极端场景可能漏判冷却。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public class QuotaAlertEmitter {

    /** alertType：阈值型（QA-2）。 */
    public static final String ALERT_THRESHOLD = "QUOTA_THRESHOLD_REACHED";
    /** alertType：预测型（QA-3）。 */
    public static final String ALERT_FORECAST = "QUOTA_FORECAST_EXHAUST";

    /** 去重抓取上限（cap），与告警中心 V0-1 同款。 */
    private static final int FETCH_CAP = 1000;
    /** 单页大小（仓储上限 100）。 */
    private static final int FETCH_SIZE = 100;
    /** 最多抓取页数（10 × 100 = 1000）。 */
    private static final int MAX_PAGES = 10;

    private final ExtendedSecurityAuditService auditService;
    private final AlertStateService alertStateService;
    private final QuotaAlertProperties properties;
    private final Clock clock;

    /**
     * Spring 装配：容器无 Clock bean，用系统时钟。
     */
    @Autowired
    public QuotaAlertEmitter(final ExtendedSecurityAuditService auditService,
                             final AlertStateService alertStateService,
                             final QuotaAlertProperties properties) {
        this(auditService, alertStateService, properties, Clock.systemDefaultZone());
    }

    /**
     * 可注入时钟的构造器，便于测试固定冷却 / 静默窗口边界。
     */
    public QuotaAlertEmitter(final ExtendedSecurityAuditService auditService,
                             final AlertStateService alertStateService,
                             final QuotaAlertProperties properties,
                             final Clock clock) {
        this.auditService = auditService;
        this.alertStateService = alertStateService;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 发出一条配额阈值告警（含去重 / 冷却 / 静默联动）。
     *
     * @param signal   触发信号
     * @param dedupKey 对象粒度去重键（含租户段）
     * @return 落库完成信号；被去重跳过时为空
     */
    public Mono<Void> emitThreshold(final QuotaAlertSignal signal, final String dedupKey) {
        final String alertType = ALERT_THRESHOLD;
        final String severity = signal.critical() ? "HIGH" : "WARNING";
        final String description = buildDescription(signal);
        return shouldEmit(dedupKey, signal.window()).flatMap(emit -> {
            if (!emit) {
                return Mono.empty();
            }
            return persist(alertType, severity, description, signal, dedupKey);
        });
    }

    /**
     * 发出一条预测型告警（QA-3）。dedupKey 由调度器按天构造。
     */
    public Mono<Void> emitForecast(final String targetId, final String window,
                                   final String description, final String dedupKey) {
        return shouldEmit(dedupKey, window).flatMap(emit -> {
            if (!emit) {
                return Mono.empty();
            }
            final Map<String, Object> data = new HashMap<>();
            data.put("dedupKey", dedupKey);
            data.put("targetType", "API_KEY");
            data.put("targetId", targetId);
            data.put("window", window);
            data.put("metric", "TOKENS");
            return persistData(ALERT_FORECAST, "WARNING",
                    "配额告警 · 触顶预测", description, data);
        });
    }

    /**
     * 是否应发出：冷却检查 + 静默/解决联动检查。
     *
     * <p>做成公开方法便于单测直接断言，同时供两类告警共用。</p>
     *
     * @param dedupKey 去重键
     * @param window   窗口名（用于 RESOLVED 同周期判定）
     * @return true = 允许落库
     */
    public Mono<Boolean> shouldEmit(final String dedupKey, final String window) {
        if (dedupKey == null || dedupKey.isBlank()) {
            return Mono.just(false);
        }
        final LocalDateTime now = LocalDateTime.now(clock);
        final LocalDateTime lookback = now.minusMinutes(properties.getCooldownMinutes() * 2L);
        final AuditEventQuery query = new AuditEventQuery();
        query.setStartTime(lookback);
        query.setEndTime(now);
        query.setEventTypes(List.of(AuditEventType.SECURITY_ALERT));
        query.setPage(0);
        query.setSize(FETCH_SIZE);
        query.setSortBy("timestamp");
        query.setSortDirection("DESC");

        final Mono<List<AuditEvent>> recent = Flux.range(0, MAX_PAGES)
                .concatMap(page -> {
                    query.setPage(page);
                    return auditService.findAuditEvents(query);
                })
                .filter(event -> dedupKey.equals(dedupKeyOf(event)))
                .take(FETCH_CAP)
                .collectList();

        return recent.zipWith(alertStateService.getAll()).map(tuple -> {
            final List<AuditEvent> matches = tuple.getT1();
            final Map<String, Object> states = tuple.getT2();
            // 冷却检查：lookback 内已有同键告警（最近一条时间 >= now - cooldown）
            for (final AuditEvent event : matches) {
                if (event.getTimestamp() != null
                        && !event.getTimestamp().isBefore(now.minusMinutes(properties.getCooldownMinutes()))) {
                    log.debug("配额告警冷却期内，跳过: dedupKey={}", dedupKey);
                    return false;
                }
            }
            // 状态联动检查：同键最新一条告警的 eventId 状态
            if (!matches.isEmpty()) {
                final AuditEvent latest = matches.get(0);
                final Object state = states.get(latest.getId());
                if (state != null && suppressed(state, now, window)) {
                    log.debug("配额告警处于静默/已解决周期，跳过: dedupKey={}, eventId={}",
                            dedupKey, latest.getId());
                    return false;
                }
            }
            return true;
        });
    }

    /**
     * 状态抑制判定（公开纯函数，便于单测）：MUTED 未到期 → 抑制；RESOLVED 且本窗口周期未跨 → 抑制。
     */
    public boolean suppressed(final Object state, final LocalDateTime now, final String window) {
        if (!(state instanceof Map<?, ?> entry)) {
            return false;
        }
        final String status = asString(entry.get("status"));
        if (AlertStateService.STATUS_MUTED.equals(status)) {
            final String until = asString(entry.get("until"));
            if (until != null && !until.isBlank()) {
                try {
                    if (LocalDateTime.parse(until).isAfter(now)) {
                        return true;
                    }
                } catch (final DateTimeParseException e) {
                    return false;
                }
            }
            return false;
        }
        if (AlertStateService.STATUS_RESOLVED.equals(status) && properties.isResolvedSuppressSamePeriod()) {
            final String at = asString(entry.get("at"));
            if (at == null || at.isBlank()) {
                return false;
            }
            try {
                return sameWindowPeriod(LocalDateTime.parse(at), now, window);
            } catch (final DateTimeParseException e) {
                return false;
            }
        }
        return false;
    }

    /** RESOLVED 时间是否仍在当前窗口周期内（HOUR=同小时、DAY=同日、MONTH=同月）。 */
    private static boolean sameWindowPeriod(final LocalDateTime resolvedAt,
                                            final LocalDateTime now, final String window) {
        if (window == null) {
            return false;
        }
        return switch (window.toUpperCase(Locale.ROOT)) {
            case "HOUR" -> resolvedAt.getYear() == now.getYear()
                    && resolvedAt.getMonthValue() == now.getMonthValue()
                    && resolvedAt.getDayOfMonth() == now.getDayOfMonth()
                    && resolvedAt.getHour() == now.getHour();
            case "DAY" -> resolvedAt.toLocalDate().equals(now.toLocalDate());
            case "MONTH" -> resolvedAt.getYear() == now.getYear()
                    && resolvedAt.getMonthValue() == now.getMonthValue();
            default -> false;
        };
    }

    private Mono<Void> persist(final String alertType, final String severity,
                               final String description, final QuotaAlertSignal signal,
                               final String dedupKey) {
        final Map<String, Object> data = new HashMap<>();
        data.put("dedupKey", dedupKey);
        data.put("targetType", signal.targetType());
        data.put("targetId", signal.targetId());
        data.put("window", signal.window());
        data.put("metric", signal.metric());
        data.put("used", signal.used());
        data.put("limit", signal.limit());
        data.put("usedPercent", round1(signal.usedPercent()));
        data.put("threshold", signal.threshold());
        return persistData(alertType, severity, "配额告警 · 阈值达到", description, data);
    }

    private Mono<Void> persistData(final String alertType, final String severity,
                                   final String title, final String description,
                                   final Map<String, Object> data) {
        data.put("title", title);
        data.put("description", description);
        data.put("severity", severity);
        final SecurityAuditEvent event = SecurityAuditEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(AuditEventType.SECURITY_ALERT.name())
                .action(alertType)
                .success(true)
                .timestamp(LocalDateTime.now(clock))
                .additionalData(data)
                .build();
        return auditService.recordEvent(event)
                .subscribeOn(Schedulers.boundedElastic())
                .doOnSuccess(v -> log.info("配额告警已落库: alertType={}, dedupKey={}", alertType,
                        data.get("dedupKey")));
    }

    private static String dedupKeyOf(final AuditEvent event) {
        final Map<String, Object> metadata = event.getMetadata();
        if (metadata == null) {
            return null;
        }
        final Object key = metadata.get("dedupKey");
        return key == null ? null : String.valueOf(key);
    }

    private static double round1(final double value) {
        return Math.round(value * 10d) / 10d;
    }

    private static String asString(final Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** 阈值型 / 触顶型 description（面向运维，落库即中文，与 4 类安全告警同款做法）。 */
    static String buildDescription(final QuotaAlertSignal signal) {
        final String metricCn = "TOKENS".equals(signal.metric()) ? "Token" : "请求";
        final String subject = String.format("%s「%s」的 %s 窗口 %s 配额",
                typeLabel(signal.targetType()), signal.targetId(), signal.window(), metricCn);
        if (signal.critical()) {
            return String.format("%s已用满（%d/%d），该窗口后续请求将被 429 拒绝",
                    subject, signal.used(), signal.limit());
        }
        return String.format("%s已使用 %.1f%%（阈值 %.0f%%，限额 %d，已用 %d）",
                subject, signal.usedPercent(), signal.threshold() * 100d,
                signal.limit(), signal.used());
    }

    private static String typeLabel(final String targetType) {
        if ("API_KEY".equals(targetType)) {
            return "API Key";
        }
        if ("VIRTUAL_MODEL".equals(targetType)) {
            return "虚拟模型";
        }
        if ("MODEL".equals(targetType)) {
            return "厂商模型";
        }
        return targetType;
    }
}
