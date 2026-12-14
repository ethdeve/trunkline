/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Service;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;
import org.unreal.modelrouter.savings.attribution.SavingAttributionService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * S8 省钱归因聚合服务（T4.10）——只读 {@code token_usage.saved_amount}，不碰 Showback 口径.
 *
 * <p><b>未定价 ≠ ¥0</b>：saved_amount 为 null 的行计入 pendingRequests，不参与金额求和，
 * 展示串统一经 {@link SavingAttributionService#displayAmount} 输出「待定价」。</p>
 *
 * @author Trunkline Team
 */
@Service
public class SavingsAttributionReportService {

    private static final int MAX_SCAN = 100_000;

    private final TokenUsageRepository tokenUsageRepository;
    private final SavingAttributionService attributionService;

    public SavingsAttributionReportService(final TokenUsageRepository tokenUsageRepository,
                                           final SavingAttributionService attributionService) {
        this.tokenUsageRepository = tokenUsageRepository;
        this.attributionService = attributionService;
    }

    /** 按自然月聚合 S8 归因；明细上限与 Showback 同口径（超限只 warn，不静默丢）。 */
    public SavingsAttributionReport aggregate(final int year, final int month) {
        final LocalDateTime start = LocalDate.of(year, month, 1).atStartOfDay();
        final LocalDateTime end = start.plusMonths(1);
        final List<TokenUsageEntity> rows = tokenUsageRepository.findByTimeRange(start, end);
        final int limit = Math.min(rows.size(), MAX_SCAN);
        if (rows.size() > limit) {
            // 观测聚合非计费，超限按已读行出数并留痕
            org.slf4j.LoggerFactory.getLogger(SavingsAttributionReportService.class)
                    .warn("S8 归因明细 {} 行超过扫描上限 {}，仅聚合前 {} 行", rows.size(), MAX_SCAN, limit);
        }

        long applied = 0L;
        long priced = 0L;
        long pending = 0L;
        BigDecimal total = null;
        final Map<String, BigDecimal> byModel = new LinkedHashMap<>();
        for (int i = 0; i < limit; i++) {
            final TokenUsageEntity row = rows.get(i);
            final boolean isApplied = Boolean.TRUE.equals(row.getSavingApplied());
            if (isApplied) {
                applied++;
            }
            final BigDecimal saved = row.getSavedAmount();
            if (saved != null) {
                priced++;
                total = total == null ? saved : total.add(saved);
                final String key = row.getRoutedModel() != null && !row.getRoutedModel().isBlank()
                        ? row.getRoutedModel()
                        : (row.getModelName() != null ? row.getModelName() : "unallocated");
                byModel.merge(key, saved, BigDecimal::add);
            } else if (isApplied) {
                pending++;
            }
        }
        return new SavingsAttributionReport(year, month, limit, applied, priced, pending,
                total, attributionService.displayAmount(total), byModel);
    }
}
