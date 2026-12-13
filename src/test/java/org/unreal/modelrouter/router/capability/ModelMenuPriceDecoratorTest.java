package org.unreal.modelrouter.router.capability;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T2.6 H2 价格标签与性价比推荐测试（验收①②③）.
 */
@DisplayName("T2.6 模型菜单价格标签测试")
class ModelMenuPriceDecoratorTest {

    private static ModelCapabilityProfile profile(final String id, final String latency) {
        final ModelCapabilityProfile p = new ModelCapabilityProfile();
        p.setCanonicalId(id);
        p.setModelId(id);
        p.setLatency(latency);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static ModelMenuPriceDecorator decorator(final boolean enabled, final PriceResolver resolver) {
        final SavingsProperties props = new SavingsProperties();
        props.setPriceTagEnabled(enabled);
        final ObjectProvider<PriceResolver> provider = mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(resolver);
        return new ModelMenuPriceDecorator(provider, props);
    }

    @Test
    @DisplayName("验收①：社区版无价格 SPI → 单价标 N/A（非 ¥0）")
    void communityShowsNa() {
        final ModelMenuPriceDecorator decorator = decorator(true, null);
        final ModelMenuPriceDecorator.PriceTag tag = decorator.decorate(profile("gpt-x", "low"));
        assertEquals(ModelMenuPriceDecorator.NA, tag.unitPrice());
        assertEquals(ModelMenuPriceDecorator.NA, tag.valueForMoney());
        assertNull(tag.score());
    }

    @Test
    @DisplayName("验收②：企业版单价与价表一致；延迟缺失时性价比 N/A")
    void enterprisePriceMatchesTable() {
        final PriceResolver resolver = model -> Optional.of(
                new PriceQuote(new BigDecimal("0.01"), new BigDecimal("0.02"), "flat"));
        final ModelMenuPriceDecorator decorator = decorator(true, resolver);
        final ModelMenuPriceDecorator.PriceTag tag = decorator.decorate(profile("gpt-x", "mid"));
        assertEquals("0.01", tag.unitPrice());
        assertTrue(tag.valueForMoney().startsWith("score="));
        // 1 / (0.01 × 2) = 50
        assertEquals(new BigDecimal("50.00"), tag.score());

        final ModelMenuPriceDecorator.PriceTag noLatency = decorator.decorate(profile("gpt-y", "unknown"));
        assertEquals("0.01", noLatency.unitPrice());
        assertEquals(ModelMenuPriceDecorator.NA, noLatency.valueForMoney());
    }

    @Test
    @DisplayName("验收③：推荐按成本正比延迟排序，非纯单价")
    void recommendByCostProportionalLatency() {
        // cheap-slow: 单价 0.01 / 延迟 high(3) → 1/(0.03)=33
        // pricey-fast: 单价 0.05 / 延迟 low(1) → 1/(0.05)=20
        // 纯单价会选 cheap-slow，成本正比延迟仍选 cheap-slow（33>20），分值不同
        // 构造真正反转：mid-fast 单价 0.02/latency low → 1/0.02=50 胜出
        final PriceResolver resolver = model -> {
            final BigDecimal price = switch (model) {
                case "cheap-slow" -> new BigDecimal("0.01");
                case "mid-fast" -> new BigDecimal("0.02");
                default -> new BigDecimal("0.05");
            };
            return Optional.of(new PriceQuote(price, price, "flat"));
        };
        final ModelMenuPriceDecorator decorator = decorator(true, resolver);
        final List<ModelCapabilityProfile> ranked = decorator.recommend(List.of(
                profile("cheap-slow", "high"), profile("mid-fast", "low")));
        assertEquals("mid-fast", ranked.get(0).getCanonicalId(),
                "成本正比延迟应让低延迟模型胜出（50 > 33），而非纯单价最低者");
    }

    @Test
    @DisplayName("开关关闭时单价标 N/A")
    void disabledShowsNa() {
        final PriceResolver resolver = model -> Optional.of(
                new PriceQuote(new BigDecimal("0.01"), new BigDecimal("0.02"), "flat"));
        final ModelMenuPriceDecorator decorator = decorator(false, resolver);
        assertEquals(ModelMenuPriceDecorator.NA, decorator.decorate(profile("gpt-x", "low")).unitPrice());
    }

    @Test
    @DisplayName("延迟因子映射：low=1/mid=2/high=3/未知=null")
    void latencyFactorMapping() {
        assertEquals(BigDecimal.ONE, ModelMenuPriceDecorator.latencyFactor("low"));
        assertEquals(BigDecimal.valueOf(2), ModelMenuPriceDecorator.latencyFactor("MID"));
        assertEquals(BigDecimal.valueOf(3), ModelMenuPriceDecorator.latencyFactor("high"));
        assertNull(ModelMenuPriceDecorator.latencyFactor("unknown"));
    }
}
