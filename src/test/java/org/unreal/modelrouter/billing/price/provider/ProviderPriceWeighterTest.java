package org.unreal.modelrouter.billing.price.provider;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.model.ModelRouterProperties;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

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
}
