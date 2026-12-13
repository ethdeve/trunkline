/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.quota.QuotaTokenEstimator;

/**
 * G4 异常流量检测钩子（T2.1 接入路由拦截层）.
 *
 * <p>在 ServiceRequestHandler 选实例后的同步段调用：用请求侧 token 估算值 +
 * {@link TaskAttributionHolder} 归因标签，走 {@link AnomalyDetector} 累计判定、
 * {@link AnomalyActionRouter} 分级处置。</p>
 *
 * <p><b>默认零动作</b>：{@code anomaly-detection.enabled=false}（C 类）时整段跳过；
 * detect 模式只产审计不拦截；enforce 模式限速→熔断分级也<b>不阻断</b>请求——
 * 本钩子返回 {@link AnomalyActionRouter.Decision} 供观测/后续联动，不改变请求走向。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class AnomalyGuardHook {

    private final AnomalyDetector detector;
    private final AnomalyActionRouter router;

    public AnomalyGuardHook(final AnomalyDetector detector, final AnomalyActionRouter router) {
        this.detector = detector;
        this.router = router;
    }

    /** 是否启用（委托 Router 的 C 类开关，供调用方短路）。 */
    public boolean isEnabled() {
        return router.isEnabled();
    }

    /**
     * 记录一次请求并给出处置等级（软治理，不改变请求走向）.
     *
     * @param tenantId       租户标识
     * @param requestDto     原始请求 DTO（用于 token 估算；可为 null）
     * @param bodyHash       请求体哈希（PATTERN 维度键段；可为 null）
     * @return 处置等级
     */
    public AnomalyActionRouter.Decision observe(final String tenantId, final Object requestDto,
                                                final String bodyHash) {
        if (!router.isEnabled()) {
            return AnomalyActionRouter.Decision.NONE;
        }
        try {
            final TaskAttributionContext attribution = TaskAttributionHolder.getOrEmpty();
            final String owner = firstNonBlank(attribution.taskId(), attribution.businessLine(), tenantId);
            final long tokens = requestDto == null ? 0 : QuotaTokenEstimator.estimateUpperBound(requestDto);
            if (tokens <= 0) {
                return AnomalyActionRouter.Decision.NONE;
            }
            final long window = detector.windowSeconds();
            final long threshold = detector.tokenThreshold();
            // 频率维度：累计 + 判定（阈值取窗口×1000 作为默认异常线，仅观测口径）
            detector.accumulate(tenantId, AnomalySignal.Dimension.TOKEN,
                    AnomalySignal.Pattern.FREQUENCY, owner, tokens);
            final boolean whitelisted = router.isWhitelisted(owner);
            final AnomalySignal signal = AnomalyDetector.evaluate(
                    AnomalySignal.Dimension.TOKEN, AnomalySignal.Pattern.FREQUENCY,
                    window, tokens, threshold, whitelisted);
            return router.route(signal, owner);
        } catch (final RuntimeException e) {
            log.debug("G4 异常流量钩子跳过（fail-open）: {}", e.toString());
            return AnomalyActionRouter.Decision.NONE;
        }
    }

    private static String firstNonBlank(final String... values) {
        for (final String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
