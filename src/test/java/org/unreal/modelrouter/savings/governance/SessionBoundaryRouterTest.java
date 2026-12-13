package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.savings.governance.SessionBoundaryRouter.Decision;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * T4.6 H3 会话边界降级测试（验收①②③）.
 */
@DisplayName("T4.6 会话边界降级测试")
class SessionBoundaryRouterTest {

    @Test
    @DisplayName("验收①：会话内热缓存期锁定模型（换模型次数=0）")
    void sameSessionHotCacheLocked() {
        assertEquals(Decision.LOCKED,
                SessionBoundaryRouter.decide("s1", 0.8, 0.5, true));
        assertEquals("SESSION_CACHE_HOT_LOCK", SessionBoundaryRouter.routeReason(Decision.LOCKED));
    }

    @Test
    @DisplayName("验收②：缓存冷时会话内也允许换（但须过 S4，见 T4.4）")
    void coldCacheAllows() {
        assertEquals(Decision.ALLOW_AT_BOUNDARY,
                SessionBoundaryRouter.decide("s1", 0.2, 0.5, true));
    }

    @Test
    @DisplayName("验收③：会话边界（新会话/跨会话）允许换")
    void boundaryAllows() {
        assertEquals(Decision.ALLOW_AT_BOUNDARY,
                SessionBoundaryRouter.decide(null, 0.9, 0.5, true));
        assertEquals(Decision.ALLOW_AT_BOUNDARY,
                SessionBoundaryRouter.decide("s2", 0.9, 0.5, false));
        assertEquals("SESSION_BOUNDARY_ALLOWED",
                SessionBoundaryRouter.routeReason(Decision.ALLOW_AT_BOUNDARY));
    }

    @Test
    @DisplayName("阈值<=0 回落 0.5；边界值 0.5 归热缓存")
    void thresholdFallback() {
        assertEquals(Decision.LOCKED, SessionBoundaryRouter.decide("s1", 0.5, 0, true));
        assertEquals(Decision.ALLOW_AT_BOUNDARY, SessionBoundaryRouter.decide("s1", 0.49, 0, true));
    }
}
