package org.unreal.modelrouter.router.rule;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.billing.price.provider.CapabilityFloorContext;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;
import org.unreal.modelrouter.savings.guard.DecisionContext;
import org.unreal.modelrouter.savings.guard.NetSavingGuard;
import org.unreal.modelrouter.savings.guard.RuleDecisionClassifier;
import org.unreal.modelrouter.router.rule.model.ComplexityContext;
import org.unreal.modelrouter.router.rule.model.RuleDefinition;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4.4 S5 语义路由降档测试（验收①②③④）.
 */
@DisplayName("T4.4 语义路由降档测试")
class SemanticRoutingGuardTest {

    private SavingsProperties props;
    private SavingsConfigService config;
    private NetSavingGuard netSavingGuard;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T v) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(v);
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
        final PriceResolver resolver = new PriceResolver() {
            @Override
            public Optional<PriceQuote> resolve(final String model) {
                final BigDecimal p = model.startsWith("a") ? new BigDecimal("0.10") : new BigDecimal("0.01");
                return Optional.of(new PriceQuote(p, p, "flat"));
            }
            @Override
            public Optional<PricingResult> resolvePricing(final PricingContext c,
                    final long prompt, final long completion, final long cached) {
                return Optional.of(new PricingResult(resolve(c.modelName()).orElseThrow(),
                        new PriceDetail("flat", null, null, null, null, 0L, null, null)));
            }
        };
        netSavingGuard = new NetSavingGuard(provider(resolver), provider(null),
                new RuleDecisionClassifier(), config, props);
    }

    private static DecisionContext ctx() {
        return new DecisionContext("t1", "a-model", "b-model", 1000, 0, 100,
                null, null, null, Map.of());
    }

    /** 4 参构造：显式注入 profileService，走与生产同一条 4 参装配路径。 */
    private SemanticRoutingGuard newGuard(final ModelCapabilityProfileService profileService) {
        return new SemanticRoutingGuard(netSavingGuard, config, props, provider(profileService));
    }

    /** 构造能力不足画像：high 档目标维度为 low → meetsFloor=false。 */
    private static ModelCapabilityProfile weakProfile(final String modelName) {
        final ModelCapabilityProfile p = new ModelCapabilityProfile();
        p.setCanonicalId(modelName);
        final ModelCapabilityProfile.Strengths s = new ModelCapabilityProfile.Strengths();
        s.setReasoning(ModelCapabilityProfile.LOW);
        s.setCode(ModelCapabilityProfile.LOW);
        p.setStrengths(s);
        return p;
    }

    @Test
    @DisplayName("验收④：总闸关闭时恒放行，trace=ROUTING_DISABLED")
    void routingDisabledPasses() {
        final SemanticRoutingGuard guard = newGuard(null);
        assertFalse(guard.isRoutingEnabled());
        final SemanticRoutingGuard.GuardResult r = guard.allowRewrite("a-model", "b-model", false, ctx());
        assertTrue(r.allowRewrite());
        assertEquals("ROUTING_DISABLED", r.traceReason());
    }

    @Test
    @DisplayName("验收②：显式指定模型永不重写")
    void explicitModelNeverRewrites() {
        props.setRoutingEnabled(true);
        // 需覆盖 A 类：经 configService.set（单副本本地覆盖）
        config.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true);
        final SemanticRoutingGuard guard = new SemanticRoutingGuard(netSavingGuard, config, props,
                provider(mock(ModelCapabilityProfileService.class)));
        assertTrue(guard.isRoutingEnabled());
        assertFalse(guard.allowRewrite("a-model", "b-model", true, ctx()).allowRewrite());
        assertFalse(guard.allowRewrite("a-model", "a-model", false, ctx()).allowRewrite());
        assertFalse(guard.allowRewrite("a-model", null, false, ctx()).allowRewrite());
    }

    @Test
    @DisplayName("验收①：S4 允许则重写，拒绝则 trace 原因且不重写")
    void netSavingGate() {
        config.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true);
        final SemanticRoutingGuard guard = new SemanticRoutingGuard(netSavingGuard, config, props,
                provider(mock(ModelCapabilityProfileService.class)));
        final SemanticRoutingGuard.GuardResult allowed = guard.allowRewrite("a-model", "b-model", false, ctx());
        assertTrue(allowed.allowRewrite());
        assertEquals("S4_ALLOW", allowed.traceReason());

        // 反向（便宜→贵）被 S4 拒绝
        final DecisionContext reverse = new DecisionContext("t1", "b-model", "a-model",
                1000, 0, 100, null, null, null, Map.of());
        final SemanticRoutingGuard.GuardResult denied = guard.allowRewrite("b-model", "a-model", false, reverse);
        assertFalse(denied.allowRewrite());
        assertTrue(denied.traceReason().startsWith("S4_"));
    }

    @Test
    @DisplayName("T2 能力下限：画像不达标时拦截（覆盖此前 profileService=null 的盲区分支）")
    void capabilityFloorBlocksWeakModel() {
        config.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true);
        config.set(SavingsConfigKeys.CAPABILITY_FLOOR_ENABLED.fullKey(), true);
        final ModelCapabilityProfileService profileService = mock(ModelCapabilityProfileService.class);
        when(profileService.findByModelName("b-model"))
                .thenReturn(Optional.of(weakProfile("b-model")));
        final SemanticRoutingGuard guard = newGuard(profileService);
        final CapabilityFloorContext floor = new CapabilityFloorContext("high", "reasoning");

        // S4 放行（a-model 贵 → b-model 便宜），但 b-model 能力画像 reasoning=low → T2 拦截
        final SemanticRoutingGuard.GuardResult r =
                guard.allowRewrite("a-model", "b-model", false, ctx(), floor);
        assertFalse(r.allowRewrite());
        assertEquals("S5_CAPABILITY_FLOOR", r.traceReason());

        // floor 为空时行为不变：仍放行（T2 总闸/空 Context 短路）
        assertTrue(guard.allowRewrite("a-model", "b-model", false, ctx(),
                new CapabilityFloorContext(null, null)).allowRewrite());
    }

    @Test
    @DisplayName("S5 三条件：枚举新增且空 ComplexityContext 不命中")
    void complexityConditionsExist() {
        assertEquals(RuleDefinition.ConditionType.COMPLEXITY_LEVEL,
                RuleDefinition.ConditionType.valueOf("COMPLEXITY_LEVEL"));
        assertEquals(RuleDefinition.ConditionType.COST_TIER_OF_MODEL,
                RuleDefinition.ConditionType.valueOf("COST_TIER_OF_MODEL"));
        assertEquals(RuleDefinition.ConditionType.BUDGET_PRESSURE_SIGNAL,
                RuleDefinition.ConditionType.valueOf("BUDGET_PRESSURE_SIGNAL"));
        assertTrue(ComplexityContext.empty().isEmpty());
        assertFalse(new ComplexityContext("high", "low", "high").isEmpty());
    }

    @Test
    @DisplayName("规则引擎：原四参重载仍可用（灰度安全态）")
    void ruleEngineFourArgStillWorks() {
        final RuleEngineService engine = new RuleEngineService();
        engine.reloadRules(List.of());
        assertNull(engine.evaluate(org.unreal.modelrouter.router.model.ModelServiceRegistry.ServiceType.chat,
                "m", "127.0.0.1", Map.of()));
        final RuleDecision withEmpty = engine.evaluate(
                org.unreal.modelrouter.router.model.ModelServiceRegistry.ServiceType.chat,
                "m", "127.0.0.1", Map.of(), ComplexityContext.empty());
        assertNull(withEmpty, "空 Context 下三条件不命中");
    }
}
