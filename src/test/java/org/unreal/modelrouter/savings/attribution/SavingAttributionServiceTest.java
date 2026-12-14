package org.unreal.modelrouter.savings.attribution;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T4.10 S8 省钱归因测试（验收①③④）.
 */
@DisplayName("T4.10 省钱归因测试")
class SavingAttributionServiceTest {

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T v) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(v);
        return p;
    }

    private static SavingAttributionService service(final boolean enabled, final SavingCalculator calc) {
        final SavingsProperties props = new SavingsProperties();
        props.setSavingAttributionEnabled(enabled);
        return new SavingAttributionService(provider(calc), props);
    }

    @Test
    @DisplayName("验收①：净节省含 SwitchPenalty 摊销（TIME/TIERED 取价由 calculator 注入）")
    void netSavingWithPenalty() {
        final Optional<BigDecimal> saving = SavingAttributionService.netSaving(
                new BigDecimal("1.00"), new BigDecimal("0.60"), new BigDecimal("0.10"), null);
        assertTrue(saving.isPresent());
        assertEquals(0, new BigDecimal("0.30").compareTo(saving.get()));

        // 企业版 calculator（TIME/TIERED 口径）
        final UsageSnapshot snap = new UsageSnapshot("t1", "a", "b", 1000, 100, 0,
                "TIERED", new BigDecimal("1.00"), new BigDecimal("0.60"),
                new BigDecimal("0.10"), 0);
        final SavingCalculator calc = s -> Optional.of(new BigDecimal("0.30"));
        assertEquals(Optional.of(new BigDecimal("0.30")), service(true, calc).computeWithCalculator(snap));
    }

    @Test
    @DisplayName("验收④：失败重试损耗计入节省")
    void retryLossCounted() {
        final BigDecimal actual = new BigDecimal("0.60");
        final BigDecimal loss = SavingAttributionService.retryLoss(2, actual);
        assertEquals(0, new BigDecimal("1.20").compareTo(loss));
        final Optional<BigDecimal> saving = SavingAttributionService.netSaving(
                new BigDecimal("1.00"), actual, null, loss);
        assertEquals(0, new BigDecimal("-0.80").compareTo(saving.orElseThrow()));
        assertEquals(BigDecimal.ZERO, SavingAttributionService.retryLoss(0, actual));
    }

    @Test
    @DisplayName("验收③：社区版金额列标待定价、无 ¥0")
    void communityShowsPendingPricing() {
        assertEquals(SavingAttributionService.PENDING_PRICING, service(false, null).displayAmount(null));
        assertEquals(SavingAttributionService.PENDING_PRICING, service(true, null).displayAmount(null),
                "金额为 null（无价）必须标待定价，不写 ¥0.00");
        assertTrue(service(true, null).displayAmount(new BigDecimal("0.50")).startsWith("¥"));
        assertFalse(service(false, null).isEnabled());
    }

    @Test
    @DisplayName("C 类开关按登记键读取（Environment 优先于 properties 扁平字段）")
    void enabledReadsRegisteredKey() {
        final SavingsProperties props = new SavingsProperties(); // 默认 false
        final MockEnvironment env = new MockEnvironment()
                .withProperty("trunkline.savings.governance.saving-attribution.enabled", "true");
        assertTrue(new SavingAttributionService(null, props, env).isEnabled());
        assertFalse(new SavingAttributionService(null, props, new MockEnvironment()).isEnabled());
    }

    @Test
    @DisplayName("无价不写 ¥0：netSaving 缺基线/实际时 empty")
    void noPriceReturnsEmpty() {
        assertTrue(SavingAttributionService.netSaving(null, new BigDecimal("0.5"), null, null).isEmpty());
        assertTrue(SavingAttributionService.netSaving(new BigDecimal("1"), null, null, null).isEmpty());
    }
}
