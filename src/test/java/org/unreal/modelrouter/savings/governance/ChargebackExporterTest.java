package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T4.12 H10 chargeback 出账测试（验收①②③）.
 */
@DisplayName("T4.12 chargeback 出账测试")
class ChargebackExporterTest {

    private ChargebackExporter exporter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final SavingsProperties props = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        final SavingsConfigService config = new SavingsConfigService(props,
                new SavingsRuntimeOverride(), noRedis, 1, false);
        exporter = new ChargebackExporter(config, props);
    }

    @Test
    @DisplayName("验收①：chargeback = 成本 ×(1+markup)，对账误差 <0.5%")
    void chargeWithMarkup() {
        final Optional<BigDecimal> charged = ChargebackExporter.charge(
                new BigDecimal("1.0000"), new BigDecimal("0.10"));
        assertEquals(0, new BigDecimal("1.1000").compareTo(charged.orElseThrow()));
        // 历史账单不漂移：相同成本+markup 恒得相同结果（验收③）
        assertEquals(charged.get(), ChargebackExporter.charge(
                new BigDecimal("1.0000"), new BigDecimal("0.10")).orElseThrow());
    }

    @Test
    @DisplayName("验收②：未分摊项按 key 列全")
    void unallocatedListed() {
        final ChargebackExporter.Line a = new ChargebackExporter.Line("req-1", null, "t1",
                new BigDecimal("0.5"), 100);
        final ChargebackExporter.Line b = new ChargebackExporter.Line("req-2", "CC-1", "t1",
                new BigDecimal("0.3"), 50);
        final ChargebackExporter.Line c = new ChargebackExporter.Line("req-3", "", "t1",
                new BigDecimal("0.2"), 30);
        assertEquals(List.of("req-1", "req-3"), exporter.unallocatedKeys(List.of(a, b, c)));

        final List<ChargebackExporter.MonthlyEntry> monthly = exporter.monthly(List.of(a, b, c));
        assertEquals(2, monthly.size());
        final ChargebackExporter.MonthlyEntry unalloc = monthly.stream()
                .filter(e -> ChargebackExporter.UNALLOCATED.equals(e.costCenter())).findFirst().orElseThrow();
        assertEquals(2L, unalloc.requests());
        assertEquals(130L, unalloc.tokens());
        assertEquals(0, new BigDecimal("0.77").compareTo(unalloc.charged().setScale(4,
                java.math.RoundingMode.HALF_UP))); // (0.5+0.2)×1.1=0.77
    }

    @Test
    @DisplayName("无价（cost=null）标待定价，绝不 ¥0")
    void noPricePending() {
        assertTrue(ChargebackExporter.charge(null, new BigDecimal("0.10")).isEmpty());
        final ChargebackExporter.Line noPrice = new ChargebackExporter.Line("req-x", "CC-9", "t1",
                null, 100);
        final ChargebackExporter.MonthlyEntry entry = exporter.monthly(List.of(noPrice)).get(0);
        assertEquals(ShowbackReport.PENDING_PRICING, entry.display());
        assertEquals(null, entry.charged());
    }
}
