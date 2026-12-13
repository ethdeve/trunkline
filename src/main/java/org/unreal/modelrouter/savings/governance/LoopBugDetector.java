package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * G7 循环 bug 检测器（T1.3）。
 *
 * <p>同一 {@code tenant + taskType + 请求体哈希} 在时间窗内重复出现超阈值
 * （典型：Agent 重试循环把同 Prompt 发 N 次），越窗后只记
 * {@code LOOP_SUSPECTED} 审计、<b>不拦截请求</b>（无效调用识别先看清再治理）。</p>
 *
 * <p><b>实现口径</b>：</p>
 * <ul>
 *   <li>计数窗口复用 B 类键 {@code governance.dedup-ttl-seconds}（T1.3 卡未单列
 *       环路窗口，避免新增 45 键之外配置；文档已交代）；</li>
 *   <li>阈值 B 类 {@code governance.loop-threshold}，经 {@link SavingsConfigService}
 *       读取（热改），{@code <=0} 视为关闭；</li>
 *   <li>只在计数<b>恰好越过阈值的那一次</b>记审计，窗口内不刷屏；</li>
 *   <li>Redis 未装配 / 计数失败一律 fail-open 跳过（观测性组件不进请求关键路径）。</li>
 * </ul>
 *
 * <p><b>审计偏离</b>：{@code LOOP_SUSPECTED} 不在 AuditEventType 31 项可落库枚举，
 * 复用可落库的 {@code SYSTEM_MAINTENANCE} 类型 + action/details 标注（同 C0/T1.1
 * 审计偏离策略：不新增枚举、不碰 V1 baseline 与哈希链）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class LoopBugDetector {

    /** Redis 环路计数键前缀。 */
    public static final String REDIS_KEY_PREFIX = "savings:loop:";

    /** 环路审计动作标注（复用可落库 SYSTEM_MAINTENANCE 类型）。 */
    public static final String ACTION_LOOP_SUSPECTED = "LOOP_SUSPECTED";

    /** 键段安全长度（防超长 tenant/taskType 污染 Redis 键）。 */
    private static final int MAX_SEGMENT_LEN = 64;

    private final ObjectProvider<ReactiveStringRedisTemplate> redisProvider;
    private final SavingsConfigService configService;
    private final ObjectProvider<SecurityAuditService> auditProvider;

    public LoopBugDetector(final ObjectProvider<ReactiveStringRedisTemplate> redisProvider,
                           final SavingsConfigService configService,
                           final ObjectProvider<SecurityAuditService> auditProvider) {
        this.redisProvider = redisProvider;
        this.configService = configService;
        this.auditProvider = auditProvider;
    }

    /**
     * 记录一次同 task+prompt 调用（fire-and-forget，不阻塞请求链）。
     *
     * @param tenantId 租户标识
     * @param taskType 任务类型（可为 null，键段取 unknown）
     * @param bodyHash 请求体规范化哈希（SHA-256 hex，调用方负责）
     */
    public void record(final String tenantId, final String taskType, final String bodyHash) {
        try {
            final int threshold = configService.getInt(SavingsConfigKeys.LOOP_THRESHOLD.fullKey());
            if (threshold <= 0) {
                return; // 阈值 <=0 → 检测关闭
            }
            final ReactiveStringRedisTemplate redis = redisProvider != null
                    ? redisProvider.getIfAvailable() : null;
            if (redis == null || bodyHash == null || bodyHash.isBlank()) {
                return; // 无 Redis / 无哈希 → 观测不可用，fail-open 跳过
            }
            final long windowSeconds = Math.max(1,
                    configService.getInt(SavingsConfigKeys.DEDUP_TTL_SECONDS.fullKey()));
            final String key = REDIS_KEY_PREFIX + segment(tenantId) + ":" + segment(taskType)
                    + ":" + bodyHash;
            redis.opsForValue().increment(key)
                    .flatMap(count -> {
                        if (count == 1L) {
                            // 首次出现：设置窗口 TTL（后续计数不重置窗口，固定窗语义）
                            return redis.expire(key, Duration.ofSeconds(windowSeconds))
                                    .thenReturn(count);
                        }
                        return Mono.just(count);
                    })
                    // 恰好越过阈值的第一次记审计，窗口内不刷屏
                    .filter(count -> count == threshold + 1L)
                    .flatMap(count -> Mono.fromRunnable(() -> auditLoop(key, count)).thenReturn(count))
                    .subscribe(v -> { },
                            e -> log.debug("G7 环路计数失败（fail-open）: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.debug("G7 环路检测跳过: {}", e.toString());
        }
    }

    private void auditLoop(final String key, final Long count) {
        try {
            final SecurityAuditService audit = auditProvider != null
                    ? auditProvider.getIfAvailable() : null;
            if (audit == null) {
                return;
            }
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(ACTION_LOOP_SUSPECTED)
                    .resource("loop-detection")
                    .details("LOOP_SUSPECTED count=" + count + " key=" + key
                            + "（同 task+prompt 时间窗内重复超阈值，疑似循环 bug，仅审计不拦截）")
                    .success(true)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> log.info("G7 环路疑似已审计: count={}", count),
                    e -> log.warn("LOOP_SUSPECTED 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.warn("发送 LOOP_SUSPECTED 审计异常: {}", e.toString());
        }
    }

    /** 键段清洗：null→unknown，截断到 64 字符，冒号/空白替换防键污染。 */
    private static String segment(final String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        final String trimmed = raw.trim();
        final String limited = trimmed.length() > MAX_SEGMENT_LEN
                ? trimmed.substring(0, MAX_SEGMENT_LEN) : trimmed;
        return limited.replaceAll("[:\\s]", "_");
    }
}
