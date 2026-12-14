package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;
import org.unreal.modelrouter.savings.attribution.SavingAttributionService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S8 归因报表聚合测试：金额与 Showback 成本并列，不混算；待定价单列。
 */
@DisplayName("T4.10 S8 归因报表聚合")
class SavingsAttributionReportServiceTest {

    private static SavingAttributionService attribution(boolean enabled) {
        final SavingsProperties props = new SavingsProperties();
        props.setSavingAttributionEnabled(enabled);
        return new SavingAttributionService(null, props);
    }

    @Test
    @DisplayName("按实际模型汇总节省额，未定价的节省动作单列 pending")
    void aggregate() {
        final TokenUsageRepository repo = mock(TokenUsageRepository.class);
        when(repo.findByTimeRange(any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(List.of(
                TokenUsageEntity.builder().modelName("m1").routedModel("cheap")
                        .savingApplied(true).savedAmount(new BigDecimal("1.20")).build(),
                TokenUsageEntity.builder().modelName("m1").routedModel("cheap")
                        .savingApplied(true).savedAmount(new BigDecimal("0.30")).build(),
                TokenUsageEntity.builder().modelName("m2").routedModel("m2")
                        .savingApplied(false).savedAmount(null).build(),
                TokenUsageEntity.builder().modelName("m3").routedModel("cheap3")
                        .savingApplied(true).savedAmount(null).build()
        ));
        final SavingsAttributionReport report =
                new SavingsAttributionReportService(repo, attribution(true)).aggregate(2026, 12);
        assertEquals(4L, report.totalRequests());
        assertEquals(3L, report.appliedRequests());
        assertEquals(2L, report.pricedRequests());
        assertEquals(1L, report.pendingRequests());
        assertEquals(0, new BigDecimal("1.50").compareTo(report.totalSavedAmount()));
        assertEquals(0, new BigDecimal("1.50").compareTo(report.savedByRoutedModel().get("cheap")));
        assertEquals("¥1.50", report.displayAmount());
    }

    @Test
    @DisplayName("开关关闭：金额列有值也标待定价（C 类总闸）")
    void disabledShowsPending() {
        final TokenUsageRepository repo = mock(TokenUsageRepository.class);
        when(repo.findByTimeRange(any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(List.of(
                TokenUsageEntity.builder().routedModel("cheap")
                        .savingApplied(true).savedAmount(new BigDecimal("1.00")).build()
        ));
        final SavingsAttributionReport report =
                new SavingsAttributionReportService(repo, attribution(false)).aggregate(2026, 12);
        assertEquals(SavingAttributionService.PENDING_PRICING, report.displayAmount());
        assertEquals(0, new BigDecimal("1.00").compareTo(report.totalSavedAmount()));
    }
}
