/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * T0.2 showback 聚合口径单测（验收①②③④）。
 *
 * @author Trunkline Team
 */
@DisplayName("T0.2 showback 聚合口径")
class ShowbackReportServiceTest {

    private TokenUsageRepository repository;
    private ShowbackReportService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(TokenUsageRepository.class);
        service = new ShowbackReportService(repository);
        when(repository.findByTimeRange(any(), any())).thenAnswer(inv -> rows);
    }

    private List<TokenUsageEntity> rows;

    private static TokenUsageEntity row(final String taskId, final long prompt, final long completion,
                                        final boolean success, final String errorCode,
                                        final BigDecimal priceIn, final BigDecimal priceOut,
                                        final Boolean priceMissing) {
        return TokenUsageEntity.builder()
                .taskId(taskId)
                .businessLine(taskId == null ? null : "sales")
                .modelName("gpt-test")
                .instanceName("gpt-test")
                .promptTokens(prompt)
                .completionTokens(completion)
                .totalTokens(prompt + completion)
                .isSuccess(success)
                .errorCode(errorCode)
                .occurredAt(LocalDateTime.of(2026, 12, 15, 10, 0))
                .priceInputSnapshot(priceIn)
                .priceOutputSnapshot(priceOut)
                .priceMissing(priceMissing)
                .build();
    }

    @Test
    @DisplayName("验收①：showback token 总数与账本逐行求和误差 0；按 task 分桶")
    void tokenTotalMatchesLedger() {
        rows = List.of(
                row("t-1", 100, 50, true, null, BigDecimal.ONE, BigDecimal.TEN, false),
                row("t-2", 200, 80, true, null, BigDecimal.ONE, BigDecimal.TEN, false),
                row("t-1", 30, 20, true, null, BigDecimal.ONE, BigDecimal.TEN, false));

        final ShowbackReport report = service.aggregate(2026, 12, ShowbackReport.Dimension.TASK);

        assertEquals(3, report.totalRequests());
        assertEquals(480L, report.totalTokens());
        // t-1 = 100+50+30+20 = 200；t-2 = 200+80 = 280
        final ShowbackReport.Bucket b1 = report.buckets().stream()
                .filter(b -> "t-1".equals(b.key())).findFirst().orElseThrow();
        final ShowbackReport.Bucket b2 = report.buckets().stream()
                .filter(b -> "t-2".equals(b.key())).findFirst().orElseThrow();
        assertEquals(200L, b1.totalTokens());
        assertEquals(280L, b2.totalTokens());
        assertEquals(report.totalTokens(),
                report.buckets().stream().mapToLong(ShowbackReport.Bucket::totalTokens).sum(),
                "分桶合计必须等于账本总额");
    }

    @Test
    @DisplayName("验收②：失败请求计入 nonBillable 但仍含在总 token/成本内")
    void nonBillableCountedButNotRemoved() {
        rows = List.of(
                row("t-1", 100, 50, true, null, BigDecimal.ONE, BigDecimal.TEN, false),
                row("t-2", 200, 80, false, "RATE_LIMIT", BigDecimal.ONE, BigDecimal.TEN, false));

        final ShowbackReport report = service.aggregate(2026, 12, ShowbackReport.Dimension.TASK);

        assertEquals(2, report.totalRequests());
        assertEquals(430L, report.totalTokens(), "失败请求 token 仍在总成本内");
        assertEquals(1, report.nonBillableRequests());
        final ShowbackReport.Bucket failed = report.buckets().stream()
                .filter(b -> "t-2".equals(b.key())).findFirst().orElseThrow();
        assertEquals(1, failed.nonBillableCount());
    }

    @Test
    @DisplayName("验收③：社区版（无价快照）金额列全部 PENDING_PRICING，无 ¥0")
    void unpricedShowsPending() {
        rows = List.of(
                row("t-1", 100, 50, true, null, null, null, true),
                row("t-2", 200, 80, true, null, null, null, true));

        final ShowbackReport report = service.aggregate(2026, 12, ShowbackReport.Dimension.TASK);

        assertFalse(report.pricingAvailable());
        assertTrue(report.buckets().stream()
                .allMatch(b -> ShowbackReport.PENDING_PRICING.equals(b.amount())));
        assertTrue(report.buckets().stream().noneMatch(b -> "0.00".equals(b.amount())));
    }

    @Test
    @DisplayName("验收④：未打标行归 unallocated，分桶合计仍对账平衡")
    void unallocatedResidual() {
        rows = List.of(
                row("t-1", 100, 50, true, null, BigDecimal.ONE, BigDecimal.TEN, false),
                row(null, 60, 40, true, null, BigDecimal.ONE, BigDecimal.TEN, false));

        final ShowbackReport report = service.aggregate(2026, 12, ShowbackReport.Dimension.TASK);

        assertEquals(250L, report.totalTokens());
        assertEquals(100L, report.unallocated().totalTokens());
        final long sum = report.buckets().stream().mapToLong(ShowbackReport.Bucket::totalTokens).sum();
        assertEquals(report.totalTokens(), sum, "含 unallocated 的分桶合计 = 账本合计");
    }

    @Test
    @DisplayName("按用户/部门过滤只聚合匹配行")
    void filteredAggregation() {
        final TokenUsageEntity u1 = row("t-1", 10, 5, true, null, null, null, true);
        u1.setUserId("alice");
        final TokenUsageEntity u2 = row("t-2", 20, 5, true, null, null, null, true);
        u2.setUserId("bob");
        rows = List.of(u1, u2);

        final ShowbackReport mine = service.aggregateForUser("alice", 2026, 12, ShowbackReport.Dimension.TASK);
        assertEquals(1, mine.totalRequests());
        assertEquals(15L, mine.totalTokens());
    }
}
