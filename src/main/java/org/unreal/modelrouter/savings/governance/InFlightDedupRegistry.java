package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * G7 在途去重注册表（T1.3）。
 *
 * <p><b>本地单飞（single-flight）</b>：同一去重键的并发请求只执行一次下游链，
 * 第二个起（等待者）复用首个请求的结果（{@code cache()} 重放）而非再发上游——
 * 验收①「10 并发同请求只产生 1 次上游调用」。下游失败同样被等待者共享
 * （避免失败风暴；失败重试由调用方发起新请求）。</p>
 *
 * <p><b>跨副本标记</b>：本地首领路径向 Redis 写 {@code savings:inflight:{key}}
 * （SETNX + TTL）做在途可见性；另一副本检测到键已存在时记
 * {@code INFLIGHT_DUPLICATE} 审计并<b>仍按本地首领继续执行</b>（fail-open）——
 * 跨副本结果共享需要分布式响应缓存支撑，v1 不做等待对端结果，列预发联调评估。</p>
 *
 * <p><b>边界</b>：流式响应是一次性流不可重放，调用方（BaseAdapter）必须对
 * stream=true 的请求绕过本注册表。键在首领终态（完成/出错/取消）后从本地表移除，
 * 新请求重新发起——跨副本窗口由 Redis TTL 兜底。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class InFlightDedupRegistry {

    /** Redis 在途标记键前缀。 */
    public static final String REDIS_KEY_PREFIX = "savings:inflight:";

    /** 跨副本重复审计动作标注（复用可落库 SYSTEM_MAINTENANCE 类型，同 C0 审计偏离策略）。 */
    public static final String ACTION_INFLIGHT_DUPLICATE = "INFLIGHT_DUPLICATE";

    /** 本地在途表：dedupKey → 共享 Mono（首领终态后移除）。 */
    private final ConcurrentHashMap<String, Mono<Object>> inFlight = new ConcurrentHashMap<>();

    private final ObjectProvider<ReactiveStringRedisTemplate> redisProvider;
    private final ObjectProvider<SecurityAuditService> auditProvider;

    public InFlightDedupRegistry(
            final ObjectProvider<ReactiveStringRedisTemplate> redisProvider,
            final ObjectProvider<SecurityAuditService> auditProvider) {
        this.redisProvider = redisProvider;
        this.auditProvider = auditProvider;
    }

    /**
     * 包裹下游链：命中本地在途 → 返回共享 Mono（等待者复用首领结果）；
     * 未命中 → 本请求成为首领并写跨副本标记。首领终态后本地表移除。
     *
     * <p>首领登记延迟到<b>订阅时</b>（Mono.defer）：装配后未订阅的链路不占位，
     * 不会挡住后续相同请求。</p>
     *
     * @param dedupKey    去重键（建议 {@code tenant|bodyHash}，调用方保证租户隔离）
     * @param ttlSeconds  跨副本标记 TTL（秒），&lt;=0 时跳过 Redis 标记（仅本地合并）
     * @param downstream  首领要执行的下游链（惰性：未被订阅就不发上游）
     * @param <T>         下游元素类型
     * @return 共享或本体的 Mono
     */
    @SuppressWarnings("unchecked")
    public <T> Mono<T> wrap(final String dedupKey, final long ttlSeconds, final Mono<T> downstream) {
        return (Mono<T>) (Mono) Mono.defer(() -> {
            final Mono<Object> existing = inFlight.get(dedupKey);
            if (existing != null) {
                log.debug("G7 在途去重命中（本地合并等待）: {}", dedupKey);
                return existing;
            }
            final Mono<Object> leader = (Mono<Object>) (Mono) downstream
                    .doFinally(signal -> {
                        inFlight.remove(dedupKey);
                        if (ttlSeconds > 0) {
                            // TTL<=0 时从未写标记，清理也不应触碰 Redis
                            clearRedisMarker(dedupKey);
                        }
                    })
                    .cache();
            final Mono<Object> shared = inFlight.computeIfAbsent(dedupKey, k -> leader);
            if (shared == leader) {
                // 竞态失败方（shared != leader）的 leader 未被订阅，不会发上游
                markRedisInFlight(dedupKey, ttlSeconds);
            }
            return shared;
        });
    }

    /** 当前本地在途键数（观测/测试用）。 */
    public int inFlightCount() {
        return inFlight.size();
    }

    private void markRedisInFlight(final String dedupKey, final long ttlSeconds) {
        final ReactiveStringRedisTemplate redis = redisProvider != null
                ? redisProvider.getIfAvailable() : null;
        if (redis == null || ttlSeconds <= 0) {
            return; // Redis 未装配 → 仅本地合并（跨副本标记不可用，fail-open）
        }
        redis.opsForValue()
                .setIfAbsent(REDIS_KEY_PREFIX + dedupKey, "1", Duration.ofSeconds(ttlSeconds))
                .subscribe(acquired -> {
                    if (Boolean.FALSE.equals(acquired)) {
                        log.warn("G7 跨副本在途重复: {}（另一副本正在处理同一请求，"
                                + "本副本仍按本地首领执行）", dedupKey);
                        auditDuplicate(dedupKey);
                    }
                }, e -> log.debug("G7 在途标记写入失败（fail-open）: {}", e.toString()));
    }

    private void clearRedisMarker(final String dedupKey) {
        final ReactiveStringRedisTemplate redis = redisProvider != null
                ? redisProvider.getIfAvailable() : null;
        if (redis == null) {
            return;
        }
        redis.delete(REDIS_KEY_PREFIX + dedupKey)
                .subscribe(v -> { }, e -> log.debug("G7 在途标记清理失败: {}", e.toString()));
    }

    private void auditDuplicate(final String dedupKey) {
        try {
            final SecurityAuditService audit = auditProvider != null
                    ? auditProvider.getIfAvailable() : null;
            if (audit == null) {
                return;
            }
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(ACTION_INFLIGHT_DUPLICATE)
                    .resource("inflight-dedup")
                    .details("INFLIGHT_DUPLICATE dedupKey=" + dedupKey)
                    .success(true)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> { },
                    e -> log.warn("INFLIGHT_DUPLICATE 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.warn("发送 INFLIGHT_DUPLICATE 审计异常: {}", e.toString());
        }
    }
}
