/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.time.Duration;

/**
 * G4 异常流量检测器（T2.1）.
 *
 * <p>按 <b>token / 费用维度</b>（非 QPS）在固定窗口内累计计数，与阈值比较产出
 * {@link AnomalySignal}。三不对称模式：</p>
 * <ul>
 *   <li>FREQUENCY：短窗内 token 突增（计数键含租户+维度）；</li>
 *   <li>PATTERN：同一请求体哈希的 token 累计（与 G7 环路相邻但按 token 计）；</li>
 *   <li>OWNERSHIP：单一归属方（taskId/businessLine）的 token 累计占比。</li>
 * </ul>
 *
 * <p><b>无新配置键</b>：窗口复用 {@code governance.dedup-ttl-seconds}（B 类），
 * 阈值复用 {@code governance.loop-threshold}（B 类，调用方按需换算单位），
 * 均在既有 45 键清单内（方案 T2.1 配置键 anomaly.mode / anomaly.whitelist.*
 * 由 {@link AnomalyActionRouter} 读取，本类不重复声明）。</p>
 *
 * <p><b>白名单学习期</b>：命中 {@code governance.anomaly.whitelist.*} 的归属方
 * 直接产出 anomaly=false 信号（由调用方传入 whitelisted 标志，配置读取归 Router）。</p>
 *
 * <p>Redis 未装配 / 计数失败一律 fail-open（观测组件不进请求关键路径）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class AnomalyDetector {

    /** Redis 计数键前缀。 */
    public static final String REDIS_KEY_PREFIX = "savings:anomaly:";

    /** 键段安全长度。 */
    private static final int MAX_SEGMENT_LEN = 64;

    private final ObjectProvider<ReactiveStringRedisTemplate> redisProvider;
    private final SavingsConfigService configService;

    public AnomalyDetector(final ObjectProvider<ReactiveStringRedisTemplate> redisProvider,
                           final SavingsConfigService configService) {
        this.redisProvider = redisProvider;
        this.configService = configService;
    }

    /**
     * 判定一次 token/费用计数是否构成异常流量.
     *
     * <p>方法本身是<b>纯判定</b>（已知观测值时零 IO、可直接单测）；Redis 累计由
     * {@link #accumulate(String, AnomalySignal.Dimension, AnomalySignal.Pattern, String, long)}
     * 独立承担，两者解耦——调用方可选择先累计再判定，或直接用外部计数源判定。</p>
     *
     * @param dimension 维度
     * @param pattern   模式
     * @param windowSeconds 窗口秒数
     * @param observed 观测累计值
     * @param threshold 阈值（&lt;=0 视为关闭，恒返回 anomaly=false）
     * @param whitelisted 是否命中白名单（学习期直放）
     * @return 异常信号
     */
    public static AnomalySignal evaluate(final AnomalySignal.Dimension dimension,
                                         final AnomalySignal.Pattern pattern,
                                         final long windowSeconds,
                                         final long observed,
                                         final long threshold,
                                         final boolean whitelisted) {
        final boolean anomaly = !whitelisted && threshold > 0 && observed > threshold;
        return new AnomalySignal(dimension, pattern, Math.max(0, windowSeconds),
                Math.max(0, observed), threshold, anomaly);
    }

    /**
     * 在 Redis 固定窗口内累加 token/费用计数（fire-and-forget，不阻塞请求链）.
     *
     * @param tenantId  租户标识
     * @param dimension 维度
     * @param pattern   模式
     * @param keySegment 归属键段（请求体哈希 / taskId / businessLine；可为 null）
     * @param amount    累加量（token 数或费用整数化；&lt;=0 忽略）
     */
    public void accumulate(final String tenantId, final AnomalySignal.Dimension dimension,
                           final AnomalySignal.Pattern pattern, final String keySegment,
                           final long amount) {
        try {
            if (amount <= 0) {
                return;
            }
            final ReactiveStringRedisTemplate redis = redisProvider != null
                    ? redisProvider.getIfAvailable() : null;
            if (redis == null) {
                return;
            }
            final long windowSeconds = Math.max(1,
                    configService.getInt(SavingsConfigKeys.DEDUP_TTL_SECONDS.fullKey()));
            final String key = REDIS_KEY_PREFIX + segment(tenantId) + ":"
                    + dimension.name() + ":" + pattern.name() + ":" + segment(keySegment);
            redis.opsForValue().increment(key, amount)
                    .flatMap(count -> count == 1L
                            ? redis.expire(key, Duration.ofSeconds(windowSeconds)).thenReturn(count)
                            : reactor.core.publisher.Mono.just(count))
                    .subscribe(v -> { },
                            e -> log.debug("G4 异常流量计数失败（fail-open）: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.debug("G4 异常流量检测跳过: {}", e.toString());
        }
    }

    /** 读取窗口秒数（B 类 dedup-ttl-seconds，供调用方判定用）。 */
    public long windowSeconds() {
        return Math.max(1, configService.getInt(SavingsConfigKeys.DEDUP_TTL_SECONDS.fullKey()));
    }

    /**
     * 读取 token 异常阈值（复用 B 类 {@code governance.loop-threshold} 作基线 × 100）.
     *
     * <p>方案 T2.1 未单列 token 阈值键（45 键纪律不新增）；以环路阈值为基线放大，
     * 默认 3×100=300 token/窗口。&lt;=0 视为关闭。</p>
     *
     * @return 异常判定阈值
     */
    public long tokenThreshold() {
        final int base = configService.getInt(SavingsConfigKeys.LOOP_THRESHOLD.fullKey());
        return base <= 0 ? 0 : base * 100L;
    }

    /** 键段清洗：null→unknown，截断 64，冒号/空白替换防键污染。 */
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
