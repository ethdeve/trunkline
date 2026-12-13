/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

/**
 * H3 会话边界降级（T4.6）——会话内模型粘性，避免逐跳切换反贵 3.5×.
 *
 * <p>规则：缓存命中率 ≥ {@code session-boundary.cache-hot-threshold}（B 类，默认 0.5）的
 * "热缓存期"锁定当前模型（验收②）；会话边界（新会话/缓存冷）才允许换模型，且换前必须过
 * S4 守卫（验收③，由调用方串联）。会话内换模型次数=0 由锁定实现保证（验收①）。</p>
 *
 * <p>本类是纯判定组件（给定会话与热度即可判定，零 IO）；会话状态由调用方在同步段构造，
 * 不经 ThreadLocal。C 类 session-boundary.enabled 默认 false，关闭时恒允许切换（零行为变更）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class SessionBoundaryRouter {

    /** 切换判定。 */
    public enum Decision {
        LOCKED, ALLOW_AT_BOUNDARY
    }

    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public SessionBoundaryRouter(final SavingsConfigService configService,
                                 final SavingsProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    /** 开关（C 类冷生效）。 */
    public boolean isEnabled() {
        return properties.isSessionBoundaryEnabled();
    }

    /**
     * 是否允许换模型（纯函数）.
     *
     * @param sessionId     会话 ID（null/空视为新会话边界，允许切换）
     * @param cacheHitRatio 缓存命中率（0~1）；&lt;0 视为未知=冷
     * @param threshold     热缓存阈值（0~1；&lt;=0 时用 B 类配置值）
     * @param sameSession   是否同一会话内连续请求
     * @return 判定
     */
    public static Decision decide(final String sessionId, final double cacheHitRatio,
                                  final double threshold, final boolean sameSession) {
        if (sessionId == null || sessionId.isBlank() || !sameSession) {
            return Decision.ALLOW_AT_BOUNDARY;  // 新会话/跨会话边界
        }
        final double effective = threshold > 0 ? threshold : 0.5d;
        return cacheHitRatio >= effective ? Decision.LOCKED : Decision.ALLOW_AT_BOUNDARY;
    }

    /** 带配置的判定入口；开关关闭恒 ALLOW。 */
    public Decision evaluate(final String sessionId, final double cacheHitRatio,
                             final boolean sameSession) {
        if (!isEnabled()) {
            return Decision.ALLOW_AT_BOUNDARY;
        }
        final double threshold = configService.getDouble(
                SavingsConfigKeys.SESSION_BOUNDARY_CACHE_HOT_THRESHOLD.fullKey());
        return decide(sessionId, cacheHitRatio, threshold, sameSession);
    }

    /** H8 trace 的 route_reason 串（供降级透明通知展示）。 */
    public static String routeReason(final Decision decision) {
        return decision == Decision.LOCKED ? "SESSION_CACHE_HOT_LOCK" : "SESSION_BOUNDARY_ALLOWED";
    }
}
