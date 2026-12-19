/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.persistence.store.OssModelPriceStore;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 社区版价格解析器单测（V21 下沉）：有价 / 半价 / 双 0 / 缓存加权 / R31 无参四入口。
 *
 * @author Trunkline Team
 */
class CommunityPriceResolverTest {

    private OssModelPriceStore store;
    private CommunityPriceResolver resolver;

    @BeforeEach
    void setUp() {
        store = mock(OssModelPriceStore.class);
        resolver = new CommunityPriceResolver(store);
    }

    private static OssModelPriceStore.PriceRow row(final BigDecimal in, final BigDecimal out,
                                                   final BigDecimal cache, final boolean enabled) {
        return new OssModelPriceStore.PriceRow("m1", "openai", in, out, cache, "CNY", enabled, null);
    }

    @Test
    @DisplayName("resolve 有价：两主价齐全返回 oss-flat 报价")
    void resolvePriced() {
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), true)));
        final PriceQuote quote = resolver.resolve("m1").orElseThrow();
        assertEquals(new BigDecimal("0.1"), quote.priceInput());
        assertEquals(new BigDecimal("0.2"), quote.priceOutput());
        assertEquals("oss-flat", quote.version());
    }

    @Test
    @DisplayName("resolve 无价 / 半价 / 停用 / 双 0 / 表不可读 → empty")
    void resolveUnpriced() {
        when(store.find("m1")).thenReturn(Optional.empty());
        assertTrue(resolver.resolve("m1").isEmpty());
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), null, null, true)));
        assertTrue(resolver.resolve("m1").isEmpty());
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                null, false)));
        assertTrue(resolver.resolve("m1").isEmpty());
        when(store.find("m1")).thenReturn(Optional.of(row(BigDecimal.ZERO, BigDecimal.ZERO, null, true)));
        assertTrue(resolver.resolve("m1").isEmpty(), "D2 无 FREE：双 0 必须按未定价处理");
        when(store.find("m1")).thenThrow(new RuntimeException("db down"));
        assertTrue(resolver.resolve("m1").isEmpty(), "表不可读 fail-soft");
    }

    @Test
    @DisplayName("缓存加权：cache>0 时 effectiveInput 六位 HALF_UP、version 指纹与六项分项")
    void resolvePricingWithCache() {
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), true)));
        final PriceResolver.PricingResult result = resolver.resolvePricing(
                PriceResolver.PricingContext.of("default", "m1"), 1000L, 500L, 200L).orElseThrow();
        assertEquals(new BigDecimal("0.090000"), result.quote().priceInput());
        assertEquals(new BigDecimal("0.2"), result.quote().priceOutput());
        assertEquals("oss-flat#C200@0.05", result.quote().version());

        final PriceResolver.PriceDetail d = result.detail();
        assertEquals("FLAT", d.mode());
        assertEquals("80.0", d.cacheMissAmount());
        assertEquals("10.00", d.cacheHitAmount());
        assertEquals("0.190000", d.exactCost());
        assertEquals("0.090000", d.effectiveInput());
        assertEquals(200L, d.cacheTokens());
        assertEquals("0.05", d.cacheHitUnitPrice());
        assertEquals("0.1", d.cacheMissUnitPrice());
    }

    @Test
    @DisplayName("cache=0：version 保持 oss-flat，detail 无缓存分项")
    void resolvePricingNoCache() {
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), true)));
        final PriceResolver.PricingResult result = resolver.resolvePricing(
                PriceResolver.PricingContext.of("default", "m1"), 1000L, 500L, 0L).orElseThrow();
        assertEquals(0, new BigDecimal("0.1").compareTo(result.quote().priceInput()));
        assertEquals("oss-flat", result.quote().version());
        assertEquals(0L, result.detail().cacheTokens());
        assertEquals("0.1", result.detail().effectiveInput());
    }

    @Test
    @DisplayName("priceCache=NULL 回落输入价；cache>prompt 截断到 prompt")
    void cacheFallbackAndClamp() {
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                null, true)));
        PriceResolver.PricingResult result = resolver.resolvePricing(
                PriceResolver.PricingContext.of("default", "m1"), 1000L, 0L, 200L).orElseThrow();
        assertEquals("0.1", result.detail().cacheHitUnitPrice(), "缓存价 NULL → 回落 price_input");
        assertEquals(0, new BigDecimal("0.1").compareTo(result.quote().priceInput()), "c=p 时加权不变");

        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), true)));
        result = resolver.resolvePricing(PriceResolver.PricingContext.of("default", "m1"), 100L, 0L, 500L)
                .orElseThrow();
        assertEquals("oss-flat#C100@0.05", result.quote().version(), "cache 截断到 prompt");
        assertEquals(100L, result.detail().cacheTokens());
    }

    @Test
    @DisplayName("resolveWithBusinessContext 与 resolvePricing 同价（走加权，不绕过）")
    void resolveWithBusinessContextDelegates() {
        when(store.find("m1")).thenReturn(Optional.of(row(new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), true)));
        final PriceQuote quote = resolver.resolveWithBusinessContext(
                PriceResolver.PricingContext.of("default", "m1"), 1000L, 500L, 200L).orElseThrow();
        assertEquals(new BigDecimal("0.090000"), quote.priceInput());
    }

    @Test
    @DisplayName("hasAnyPrice 三态由 Store 决定")
    void hasAnyPriceDelegates() {
        when(store.hasAnyPrice()).thenReturn(true);
        assertTrue(resolver.hasAnyPrice());
        when(store.hasAnyPrice()).thenReturn(false);
        assertFalse(resolver.hasAnyPrice());
    }

    @Test
    @DisplayName("R31：无参构造 store=null 时四入口恒 empty/false，不抛 NPE")
    void noArgConstructorNullGuard() {
        final CommunityPriceResolver legacy = new CommunityPriceResolver();
        assertTrue(legacy.resolve("m1").isEmpty());
        assertTrue(legacy.resolve(PriceResolver.PricingContext.of("default", "m1")).isEmpty());
        assertTrue(legacy.resolvePricing(PriceResolver.PricingContext.of("default", "m1"),
                1000L, 500L, 200L).isEmpty());
        assertTrue(legacy.resolveWithBusinessContext(PriceResolver.PricingContext.of("default", "m1"),
                1000L, 500L, 200L).isEmpty());
        assertFalse(legacy.hasAnyPrice());
    }
}
