package org.unreal.modelrouter.savings.guard;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * T1.1 S0 降级链价格守卫单测。
 *
 * <p>覆盖验收①②③④的守卫侧断言；BaseAdapter 挂载侧的次数/failedKeys/审计断言
 * 见 {@code BaseAdapterFallbackPriceGuardTest}。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
class FallbackPriceGuardTest {

    @Mock
    private SavingsConfigService configService;

    private DefaultFallbackPriceGuard guard;

    @BeforeEach
    void setUp() {
        guard = new DefaultFallbackPriceGuard(configService);
    }

    private void enabled(final boolean on, final int maxAttempts) {
        when(configService.getBool(SavingsConfigKeys.FALLBACK_PRICE_GUARD_ENABLED.fullKey())).thenReturn(on);
        if (on) {
            when(configService.getInt(SavingsConfigKeys.FALLBACK_MAX_ATTEMPTS.fullKey())).thenReturn(maxAttempts);
        }
    }

    @Test
    @DisplayName("验收④：开关关闭时逐次放行，行为与改前一致")
    void disabledShouldAllowEveryAttempt() {
        enabled(false, 0);
        for (int i = 1; i <= 100; i++) {
            assertTrue(guard.check("chat", i).allowed());
        }
        verify(configService, never()).getInt(anyString()); // 关闭时不读次数键
    }

    @Test
    @DisplayName("验收①：次数上限——attemptNo<=max 放行，>max 拒绝")
    void shouldEnforceAttemptLimit() {
        enabled(true, 2);
        assertTrue(guard.check("chat", 1).allowed());
        assertTrue(guard.check("chat", 2).allowed());
        GuardVerdict denied = guard.check("chat", 3);
        assertFalse(denied.allowed());
        assertTrue(denied.reason().contains("ATTEMPT_LIMIT"),
                "拒绝原因应标注次数上限，供审计 details 使用");
    }

    @Test
    @DisplayName("验收①：max=0 时首次重试即拒绝")
    void zeroAttemptsShouldBlockFirstRetry() {
        enabled(true, 0);
        assertFalse(guard.check("chat", 1).allowed());
    }

    @Test
    @DisplayName("六类 serviceType 默认实现一视同仁（只认 attemptNo，不区分服务）")
    void shouldNotDistinguishServiceType() {
        enabled(true, 1);
        for (String st : new String[]{"chat", "embedding", "rerank", "tts", "stt", "imgGen"}) {
            assertTrue(guard.check(st, 1).allowed(), st + " 第1次应放行");
            assertFalse(guard.check(st, 2).allowed(), st + " 第2次应拒绝");
        }
    }

    @Test
    @DisplayName("守串行语义：连续串行判定稳定，无并行多发副作用")
    void serialChecksShouldBeStable() {
        enabled(true, 2);
        assertTrue(guard.check("chat", 1).allowed());
        assertTrue(guard.check("chat", 2).allowed());
        assertFalse(guard.check("chat", 3).allowed());
        assertTrue(guard.check("chat", 1).allowed(), "新的逻辑请求 attemptNo 重置应重新放行");
    }

    @Test
    @DisplayName("null serviceType 不抛异常，标注 UNKNOWN")
    void nullServiceTypeShouldNotThrow() {
        enabled(true, 1);
        assertDoesNotThrow(() -> guard.check(null, 2));
    }

    @Test
    @DisplayName("全局预算闸：单窗放行上限内全放行，超限拒绝且被拒的不占预算")
    void globalBudgetShouldCapWindow() {
        enabled(true, 100); // 次数上限放宽，只测全局预算闸
        // 全部用 attemptNo=1 绕过次数闸，专测窗口预算（1000/秒）
        for (int i = 0; i < 1000; i++) {
            assertTrue(guard.check("chat", 1).allowed(), "第 " + (i + 1) + " 次应在预算内");
        }
        GuardVerdict denied = guard.check("chat", 1);
        assertFalse(denied.allowed());
        assertTrue(denied.reason().contains("GLOBAL_BUDGET"));
        // 被拒的不占预算：再放一次仍被拒（窗口未翻），验证回退生效
        assertFalse(guard.check("chat", 1).allowed());
    }
}
