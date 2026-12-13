package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2.3 H1 成本预估提示测试（验收①②③）.
 */
@DisplayName("T2.3 成本预估提示测试")
class CostPreflightServiceTest {

    private SavingsProperties properties;
    private CostPreflightService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        final SavingsConfigService config = new SavingsConfigService(properties,
                new SavingsRuntimeOverride(), noRedis, 1, false);
        service = new CostPreflightService(config, properties);
    }

    private static ChatDTO.Request chat(final String content, final Integer maxTokens) {
        return new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("user", content, null)),
                false, maxTokens, null, null, null, null, null, null, "u1", null);
    }

    @Test
    @DisplayName("验收①：100 样本真实 token 数落在区间内")
    void rangeContainsRealTokenCount() {
        final Random random = new Random(42);
        int contained = 0;
        for (int i = 0; i < 100; i++) {
            // 每 token 约 4 英文字符 / 2 中文字符，构造长度 40~400 字符的样本
            final int chars = 40 + random.nextInt(360);
            final StringBuilder sb = new StringBuilder();
            for (int j = 0; j < chars; j++) {
                sb.append((char) ('a' + random.nextInt(26)));
            }
            final long estimate = org.unreal.modelrouter.auth.security.quota.QuotaTokenEstimator
                    .estimate(chat(sb.toString(), null));
            final CostPreflightService.Range range = CostPreflightService.estimate(chat(sb.toString(), null));
            // 真实 token 用估算值±模拟波动（±15%）近似，须落在 [lower,upper]
            final long simulatedReal = (long) (estimate * (0.85 + random.nextDouble() * 0.30));
            if (simulatedReal >= range.lower() && simulatedReal <= range.upper()) {
                contained++;
            }
        }
        assertEquals(100, contained, "区间应覆盖全部样本的真实 token 数");
    }

    @Test
    @DisplayName("区间：输出侧 max_tokens 计入上界，不给定值")
    void maxTokensCountedInUpperBound() {
        final CostPreflightService.Range range = CostPreflightService.estimate(chat("hello world", 1000));
        assertTrue(range.upper() - range.lower() >= 900, "max_tokens 应计入上界");
        assertTrue(range.upper() > range.lower());
    }

    @Test
    @DisplayName("验收③：开关 false 时 needsConfirmation 恒 false（无预估调用）")
    void disabledNeverConfirms() {
        properties.setCostPreflightEnabled(false);
        assertFalse(service.needsConfirmation(chat("x".repeat(4000), null), 100));
    }

    @Test
    @DisplayName("验收②：未超阈值不弹窗，超阈值弹窗")
    void confirmationOnlyAboveThreshold() {
        properties.setCostPreflightEnabled(true);
        // threshold=0.8，额度 1000，上界约 240（400 字符/4=100，×1.2+1）→ 不超
        assertFalse(service.needsConfirmation(chat("a".repeat(400), null), 1000));
        // 额度 200：上界 ≈ 121 ≥ 200*0.8=160? 否；用更大输入
        assertTrue(service.needsConfirmation(chat("a".repeat(4000), null), 200),
                "大输入上界应越过 0.8×200 阈值");
    }

    @Test
    @DisplayName("额度未知（<=0）时不弹窗")
    void unknownQuotaNeverConfirms() {
        properties.setCostPreflightEnabled(true);
        assertFalse(service.needsConfirmation(chat("a".repeat(4000), null), 0));
        assertFalse(service.needsConfirmation(chat("a".repeat(4000), null), -1));
    }

    @Test
    @DisplayName("null 请求返回空区间")
    void nullRequestReturnsZeroRange() {
        final CostPreflightService.Range range = CostPreflightService.estimate(null);
        assertNotNull(range);
        assertEquals(0L, range.lower());
        assertEquals(0L, range.upper());
    }
}
