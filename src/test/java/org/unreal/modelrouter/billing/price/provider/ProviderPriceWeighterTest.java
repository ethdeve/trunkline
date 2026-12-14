package org.unreal.modelrouter.billing.price.provider;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.model.ModelRouterProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4.1 S1 渠道比价路由测试（验收①②③）.
 */
@DisplayName("T4.1 渠道比价路由测试")
class ProviderPriceWeighterTest {

    private SavingsProperties props;
    private ChannelPriceProvider provider;

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ChannelPriceProvider> providerOf(final ChannelPriceProvider p) {
        final ObjectProvider<ChannelPriceProvider> o = mock(ObjectProvider.class);
        lenient().when(o.getIfAvailable()).thenReturn(p);
        return o;
    }

    private static ModelRouterProperties.ModelInstance inst(final String id, final String provider) {
        final ModelRouterProperties.ModelInstance i = new ModelRouterProperties.ModelInstance();
        i.setId(id);
        i.setBaseUrl("http://" + id);
        i.setTags(Map.of("provider", provider));
        return i;
    }

    @BeforeEach
    void setUp() {
        props = new SavingsProperties();
        // 默认价表：cheap=0.01, pricey=0.02（价差 100% ≥20%）
        provider = (model, p) -> switch (p) {
            case "cheap" -> Optional.of(new BigDecimal("0.01"));
            case "pricey" -> Optional.of(new BigDecimal("0.02"));
            default -> Optional.empty();
        };
    }

    @Test
    @DisplayName("验收①：同模型两渠道价差≥20%，低价渠道优先（软权重）")
    void lowPriceChannelFirst() {
        props.setProviderPriceRoutingEnabled(true);
        final ProviderPriceWeighter weighter = new ProviderPriceWeighter(providerOf(provider), props);
        final List<ModelRouterProperties.ModelInstance> ordered = weighter.orderByPrice("gpt-4o",
                List.of(inst("i-pricey", "pricey"), inst("i-cheap", "cheap")));
        assertEquals("i-cheap", ordered.get(0).getId(), "低价渠道应排在前面");
        assertEquals("i-pricey", ordered.get(1).getId());
    }

    @Test
    @DisplayName("验收②：无价渠道置后且保持原相对顺序（回落现状）")
    void noPriceChannelsKeepOrder() {
        props.setProviderPriceRoutingEnabled(true);
        final ProviderPriceWeighter weighter = new ProviderPriceWeighter(providerOf(provider), props);
        final List<ModelRouterProperties.ModelInstance> ordered = weighter.orderByPrice("gpt-4o",
                List.of(inst("i-no1", "unknown1"), inst("i-cheap", "cheap"), inst("i-no2", "unknown2")));
        assertEquals("i-cheap", ordered.get(0).getId());
        assertEquals("i-no1", ordered.get(1).getId(), "无价渠道保序");
        assertEquals("i-no2", ordered.get(2).getId());
    }

    @Test
    @DisplayName("验收③：社区版空实现 / 开关关闭 → 逐实例一致")
    void communityAndDisabledNoChange() {
        final List<ModelRouterProperties.ModelInstance> original =
                List.of(inst("i-pricey", "pricey"), inst("i-cheap", "cheap"));
        props.setProviderPriceRoutingEnabled(false);
        assertEquals(original, new ProviderPriceWeighter(providerOf(provider), props)
                .orderByPrice("gpt-4o", original));

        props.setProviderPriceRoutingEnabled(true);
        final ChannelPriceProvider none = (m, p) -> Optional.empty();
        assertEquals(original, new ProviderPriceWeighter(providerOf(none), props)
                .orderByPrice("gpt-4o", original));
    }

    @Test
    @DisplayName("验收②硬约束：延迟升 >10% 时价格权重被压制")
    void latencyHardConstraint() {
        assertTrue(ProviderPriceWeighter.priceWeightAllowed(1.10));
        assertFalse(ProviderPriceWeighter.priceWeightAllowed(1.15));
        assertFalse(ProviderPriceWeighter.priceWeightAllowed(1.5));
    }

    // ========== B1：能力下限开关走热配置（A 类）==========

    @Test
    @DisplayName("B1：能力下限开关走 SavingsConfigService 热值（与 S5 同源）")
    void capabilityFloorSwitchUsesHotConfig() {
        final String key = SavingsConfigKeys.CAPABILITY_FLOOR_ENABLED.fullKey();
        final SavingsConfigService hot = mock(SavingsConfigService.class);
        when(hot.getBool(key)).thenReturn(true);
        final ProviderPriceWeighter weighter =
                new ProviderPriceWeighter(providerOf(provider), null, props, hot);
        assertTrue(weighter.isCapabilityFloorEnabled(), "覆盖值 true 应生效");
        when(hot.getBool(key)).thenReturn(false);
        assertFalse(weighter.isCapabilityFloorEnabled(), "覆盖值 false 应生效");
        // 兼容旧构造：configService=null 回落 properties 静态值
        props.setCapabilityFloorEnabled(true);
        assertTrue(new ProviderPriceWeighter(providerOf(provider), props).isCapabilityFloorEnabled());
    }

    // ========== B2：unknown ≠ false ==========

    private static ModelCapabilityProfile profile(final String code, final String chinese,
                                                  final String math, final String reasoning) {
        final ModelCapabilityProfile p = new ModelCapabilityProfile();
        final ModelCapabilityProfile.Strengths s = new ModelCapabilityProfile.Strengths();
        s.setCode(code);
        s.setChinese(chinese);
        s.setMath(math);
        s.setReasoning(reasoning);
        p.setStrengths(s);
        return p;
    }

    @Test
    @DisplayName("B2：high 档目标维 unknown 不惩罚（放行）；low 拦截")
    void highFloorUnknownPassLowBlock() {
        final CapabilityFloorContext highCode = new CapabilityFloorContext("high", "code");
        assertTrue(ProviderPriceWeighter.meetsFloor(
                profile(ModelCapabilityProfile.UNKNOWN, "low", "low", "low"), highCode),
                "code 维 unknown 不应被当成能力不足");
        assertFalse(ProviderPriceWeighter.meetsFloor(profile("low", "high", "high", "high"), highCode));
        assertTrue(ProviderPriceWeighter.meetsFloor(profile("mid", "low", "low", "low"), highCode));
    }

    @Test
    @DisplayName("B2：mid 档四维全 unknown 放行；有已知维度且全 low 才拦截")
    void midFloorAllUnknownPass() {
        final CapabilityFloorContext mid = new CapabilityFloorContext("mid", "reasoning");
        assertTrue(ProviderPriceWeighter.meetsFloor(
                profile(ModelCapabilityProfile.UNKNOWN, ModelCapabilityProfile.UNKNOWN,
                        ModelCapabilityProfile.UNKNOWN, ModelCapabilityProfile.UNKNOWN), mid));
        assertFalse(ProviderPriceWeighter.meetsFloor(
                profile(ModelCapabilityProfile.UNKNOWN, "low", ModelCapabilityProfile.UNKNOWN, "low"), mid),
                "有已知维度且全为 low → 拦截");
        assertTrue(ProviderPriceWeighter.meetsFloor(
                profile(ModelCapabilityProfile.UNKNOWN, "mid", ModelCapabilityProfile.UNKNOWN, "low"), mid),
                "有任一已知维度 ≥mid → 放行");
        assertFalse(ProviderPriceWeighter.meetsFloor(profile("low", "low", "low", "low"), mid));
        // low/unknown 档位不限制
        assertTrue(ProviderPriceWeighter.meetsFloor(profile("low", "low", "low", "low"),
                new CapabilityFloorContext("low", "code")));
    }
}
