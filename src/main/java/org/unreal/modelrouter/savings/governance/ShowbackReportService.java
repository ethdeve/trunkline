/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * showback 成本分摊聚合服务（T0.2 / G10）。
 *
 * <p><b>口径</b>：一律以 {@code token_usage} 账本为准（逐笔用量 + 成交价快照），
 * 不按 api_call_history 口径出数（取舍见 T0.1）。所有分桶从同一批明细行聚合，
 * 故 token 总数与账本逐行求和误差为 0（验收①）。</p>
 *
 * <p><b>nonBillable</b>：失败 / 限流 / 过滤请求计入行数与 token，但单列 nonBillableCount，
 * 不从总成本剔除（验收②）。</p>
 *
 * <p><b>金额</b>：读落库时的成交价快照（O1），不查实时价格表——历史账单不被改价漂移。
 * 社区版快照恒空 → 金额列 {@code PENDING_PRICING}（未定价 ≠ ¥0，验收③）。</p>
 *
 * <p><b>unallocated</b>：维度标签为空的明细行归此桶，保证分桶合计 = 账本合计（验收④）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public class ShowbackReportService {

    /** 单次聚合明细上限（cap，防超大月报拖垮内存；超出部分记 warn，口径按已读行）。 */
    private static final int MAX_SCAN = 100_000;

    private final TokenUsageRepository tokenUsageRepository;

    public ShowbackReportService(final TokenUsageRepository tokenUsageRepository) {
        this.tokenUsageRepository = tokenUsageRepository;
    }

    /**
     * 按维度聚合指定月份的 showback 报表。
     *
     * @param year      年份
     * @param month     月份（1-12）
     * @param dimension 聚合维度
     * @return 报表
     */
    public ShowbackReport aggregate(final int year, final int month,
                                    final ShowbackReport.Dimension dimension) {
        return aggregate(year, month, dimension, null);
    }

    /** 仅当前用户的 showback（账单可见性 H5：个人只看到自己）。 */
    public ShowbackReport aggregateForUser(final String userId, final int year, final int month,
                                           final ShowbackReport.Dimension dimension) {
        return aggregate(year, month, dimension,
                row -> userId != null && userId.equals(row.getUserId()));
    }

    /** 仅某部门的 showback（按业务线归属过滤）。 */
    public ShowbackReport aggregateForDepartment(final String department, final int year,
                                                 final int month,
                                                 final ShowbackReport.Dimension dimension) {
        return aggregate(year, month, dimension,
                row -> department != null && department.equals(row.getBusinessLine()));
    }

    private ShowbackReport aggregate(final int year, final int month,
                                     final ShowbackReport.Dimension dimension,
                                     final Predicate<TokenUsageEntity> filter) {
        final LocalDateTime start = LocalDate.of(year, month, 1).atStartOfDay();
        final LocalDateTime end = start.plusMonths(1);
        List<TokenUsageEntity> rows = tokenUsageRepository.findByTimeRange(start, end);
        if (filter != null) {
            rows = rows.stream().filter(filter).toList();
        }
        if (rows.size() > MAX_SCAN) {
            log.warn("showback 明细 {} 行超过扫描上限 {}，仅聚合前 {} 行",
                    rows.size(), MAX_SCAN, MAX_SCAN);
        }
        final int limit = Math.min(rows.size(), MAX_SCAN);

        final Function<TokenUsageEntity, String> keyExtractor = extractor(dimension);
        final Map<String, Acc> grouped = new LinkedHashMap<>();
        long totalRequests = 0L;
        long totalTokens = 0L;
        long nonBillable = 0L;
        boolean priced = false;

        for (int i = 0; i < limit; i++) {
            final TokenUsageEntity row = rows.get(i);
            final long tokens = row.getTotalTokens() != null ? row.getTotalTokens() : 0L;
            final boolean billable = isBillable(row);
            totalRequests++;
            totalTokens += tokens;
            if (!billable) {
                nonBillable++;
            }
            if (isPriced(row)) {
                priced = true;
            }
            final String rawKey = keyExtractor.apply(row);
            final String key = rawKey == null || rawKey.isBlank()
                    ? "unallocated" : rawKey.trim();
            grouped.computeIfAbsent(key, k -> new Acc()).add(tokens, billable, row);
        }

        // 未分配桶一定存在（验收④）：无空标签行时也要给出 zero 行，便于对账。
        grouped.putIfAbsent("unallocated", new Acc());

        final List<ShowbackReport.Bucket> buckets = new ArrayList<>(grouped.size());
        for (Map.Entry<String, Acc> entry : grouped.entrySet()) {
            final Acc acc = entry.getValue();
            final String amount = priced ? acc.amount() : ShowbackReport.PENDING_PRICING;
            buckets.add(new ShowbackReport.Bucket(entry.getKey(), acc.requests, acc.tokens,
                    acc.prompt, acc.completion, acc.nonBillable, amount));
        }
        buckets.sort(Comparator.comparingLong(ShowbackReport.Bucket::totalTokens).reversed());

        final Acc unallocated = grouped.get("unallocated");
        final ShowbackReport.Bucket unallocatedBucket = new ShowbackReport.Bucket(
                "unallocated", unallocated.requests, unallocated.tokens,
                unallocated.prompt, unallocated.completion, unallocated.nonBillable,
                priced ? unallocated.amount() : ShowbackReport.PENDING_PRICING);

        final String period = String.format("%04d-%02d", year, month);
        return new ShowbackReport(period, dimension.name().toLowerCase(), totalRequests,
                totalTokens, nonBillable, priced, buckets, unallocatedBucket);
    }

    private static Function<TokenUsageEntity, String> extractor(
            final ShowbackReport.Dimension dimension) {
        return switch (dimension) {
            case TEAM -> TokenUsageEntity::getBusinessLine;
            case PRODUCT -> TokenUsageEntity::getFeature;
            case CUSTOMER -> TokenUsageEntity::getCostCenter;
            case ENVIRONMENT -> TokenUsageEntity::getTenantId;
            case MODEL -> TokenUsageEntity::getInstanceName;
            case TASK -> TokenUsageEntity::getTaskId;
        };
    }

    private static boolean isBillable(final TokenUsageEntity row) {
        if (Boolean.FALSE.equals(row.getIsSuccess())) {
            return false;
        }
        return row.getErrorCode() == null || row.getErrorCode().isBlank();
    }

    private static boolean isPriced(final TokenUsageEntity row) {
        if (Boolean.TRUE.equals(row.getPriceMissing())) {
            return false;
        }
        return row.getPriceInputSnapshot() != null && row.getPriceOutputSnapshot() != null;
    }

    /** 分桶累加器（token 数与金额口径均从明细行累加）。 */
    private static final class Acc {
        private long requests;
        private long tokens;
        private long prompt;
        private long completion;
        private long nonBillable;
        private BigDecimal amount = BigDecimal.ZERO;

        void add(final long deltaTokens, final boolean billable, final TokenUsageEntity row) {
            requests++;
            tokens += deltaTokens;
            prompt += row.getPromptTokens() != null ? row.getPromptTokens() : 0L;
            completion += row.getCompletionTokens() != null ? row.getCompletionTokens() : 0L;
            if (!billable) {
                nonBillable++;
            }
            if (isPriced(row)) {
                amount = amount.add(rowAmount(row));
            }
        }

        String amount() {
            return amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
        }
    }

    /** 按快照单价算该行金额（快照单位 ¥/千 token）。 */
    private static BigDecimal rowAmount(final TokenUsageEntity row) {
        final BigDecimal in = row.getPriceInputSnapshot();
        final BigDecimal out = row.getPriceOutputSnapshot();
        final BigDecimal promptCost = in.multiply(BigDecimal.valueOf(
                row.getPromptTokens() != null ? row.getPromptTokens() : 0L))
                .divide(BigDecimal.valueOf(1000L), 6, java.math.RoundingMode.HALF_UP);
        final BigDecimal completionCost = out.multiply(BigDecimal.valueOf(
                row.getCompletionTokens() != null ? row.getCompletionTokens() : 0L))
                .divide(BigDecimal.valueOf(1000L), 6, java.math.RoundingMode.HALF_UP);
        return promptCost.add(completionCost);
    }
}
