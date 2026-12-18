package org.unreal.modelrouter.savings.guard;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T4.2 S4 净节省守卫测试（核心验收）.
 */
@DisplayName("T4.2 净节省守卫测试")
class NetSavingGuardTest {

    private SavingsConfigService config;
    private SavingsProperties props;
    private PriceResolver resolver;
    private RuleDecisionClassifier ruleClassifier;

    @SuppressWarnings("unchecked")
    private static ObjectProvider<PriceResolver> provider(final PriceResolver r) {
        final ObjectProvider<PriceResolver> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(r);
        return p;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        props = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        config = new SavingsConfigService(props, new SavingsRuntimeOverride(), noRedis, 1, false);
        ruleClassifier = new RuleDecisionClassifier();
        // 默认价表：model-a 贵(0.10/0.10)，model-b 便宜(0.01/0.01)
        resolver = new PriceResolver() {
            @Override
            public Optional<PriceQuote> resolve(final String model) {
                final BigDecimal p = model.startsWith("a") ? new BigDecimal("0.10") : new BigDecimal("0.01");
                return Optional.of(new PriceQuote(p, p, "flat"));
            }

            @Override
            public Optional<PricingResult> resolvePricing(final PricingContext context,
                    final long prompt, final long completion, final long cached) {
                final PriceQuote q = resolve(context.modelName()).orElseThrow();
                final PriceDetail detail = new PriceDetail("flat", null, null, null, null, 0L, null, null);
                return Optional.of(new PricingResult(q, detail));
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> emptyProvider() {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(null);
        return p;
    }

    private NetSavingGuard guard() {
        return guard(resolver);
    }

    private NetSavingGuard guard(final PriceResolver r) {
        return new NetSavingGuard(provider(r), emptyProvider(), ruleClassifier, config, props);
    }

    private static DecisionContext ctx(final long prompt, final long completion, final long cached) {
        return new DecisionContext("t1", "a-model", "b-model", prompt, cached, completion,
                null, null, null, Map.of());
    }

    @Test
    @DisplayName("验收例A：高缓存命中+大价差 → allowed=true")
    void largeSavingAllowed() {
        final NetSavingDecision d = guard().evaluate(ctx(1000, 100, 0));
        assertTrue(d.allowed(), "A(0.10)→B(0.01) 大价差应允许，reason=" + d.reason());
        assertTrue(d.estimatedSaving().signum() > 0);
        assertEquals("flat", d.priceSource());
    }

    @Test
    @DisplayName("验收例B：反向换模型（便宜→贵）→ allowed=false, NET_LOSS")
    void reverseIsNetLoss() {
        final DecisionContext reverse = new DecisionContext("t1", "b-model", "a-model",
                1000, 0, 100, null, null, null, Map.of());
        final NetSavingDecision d = guard().evaluate(reverse);
        assertFalse(d.allowed());
        assertEquals("COST_RATIO_EXCEEDED", d.reason());
    }

    @Test
    @DisplayName("无价场景 → PRICE_UNAVAILABLE（绝不放行）")
    void noPriceFailsClosed() {
        final PriceResolver noPrice = model -> Optional.empty();
        final NetSavingDecision d = guard(noPrice).evaluate(ctx(1000, 100, 0));
        assertFalse(d.allowed());
        assertEquals("PRICE_UNAVAILABLE", d.reason());

        final NetSavingDecision noResolver =
                guard(null).evaluate(ctx(1000, 100, 0));
        assertFalse(noResolver.allowed());
        assertEquals("PRICE_UNAVAILABLE", noResolver.reason());
    }

    @Test
    @DisplayName("缓存占比高不再被规则层 RULE_DENY（token 膨胀交金额层，避免重复计罚）")
    void noCacheRatioDeny() {
        // 旧实现 cached/(prompt+completion)=0.90 会触发 RULE_DENY；
        // 新实现规则 1 ABSTAIN，缓存重建成本由金额层 switchPenalty 唯一计罚。
        final DecisionContext highCache = new DecisionContext("t1", "a-model", "b-model",
                100, 90, 100, null, null, null, Map.of());
        final Classification c = ruleClassifier.classify(highCache);
        assertEquals(Classification.Verdict.ABSTAIN, c.verdict());
        assertTrue(guard().evaluate(highCache).allowed(),
                "高缓存命中不应再被规则层拒绝，交金额层按净节省判定");
    }

    @Test
    @DisplayName("规则层 ABSTAIN（无会话状态）→ 仍由价格层放行")
    void abstainFallsToPriceLayer() {
        final Classification c = ruleClassifier.classify(ctx(1000, 100, 0));
        assertEquals(Classification.Verdict.ABSTAIN, c.verdict());
        assertTrue(guard().evaluate(ctx(1000, 100, 0)).allowed());
    }

    @Test
    @DisplayName("会话数据齐备：payback 轮数计算；null 上下文拒绝")
    void paybackAndNullContext() {
        final DecisionContext withTurns = new DecisionContext("t1", "a-model", "b-model",
                1000, 0, 100, 5, 0, null, Map.of());
        final NetSavingDecision d = guard().evaluate(withTurns);
        assertTrue(d.allowed());
        assertTrue(d.paybackTurns() >= 0);
        assertFalse(guard().evaluate(null).allowed());
    }

    @Test
    @DisplayName("RuleDecisionClassifier 的 ComplexityContext 三值派生")
    void complexityContextDerivation() {
        assertEquals("high", RuleDecisionClassifier.complexityLevel("code", 500));
        assertEquals("mid", RuleDecisionClassifier.complexityLevel("analysis", 500));
        assertEquals("low", RuleDecisionClassifier.complexityLevel("chat", 500));
        assertEquals("high", RuleDecisionClassifier.budgetPressure(Map.of("X-Quota-Used-Percent", "96")));
        assertEquals("normal", RuleDecisionClassifier.budgetPressure(Map.of("X-Quota-Used-Percent", "80")));
        assertEquals("openai", RuleDecisionClassifier.vendorOf("openai/gpt-4o"));
        assertFalse(RuleDecisionClassifier.vendorOf("gpt-4o").equals(
                RuleDecisionClassifier.vendorOf("claude-3")));
    }
}
