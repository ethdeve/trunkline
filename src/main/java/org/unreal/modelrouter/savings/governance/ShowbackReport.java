/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Showback 报表视图（《节降成本·开发落地方案》T0.2 / G10）。
 *
 * <p>聚合口径：一律以 {@code token_usage} 账本为准（不打标 api_call_history），
 * 与账本 token 总数误差 0。金额读落库时固化的成交价快照；社区版无价 →
 * {@link #PENDING_PRICING}，绝不写 ¥0。失败/限流/过滤请求计入 {@link #nonBillableRequests}
 * 且仍包含在总 token 内（从总成本剔除是 chargeback 阶段的事）。</p>
 *
 * @author Trunkline Team
 */
public final class ShowbackReport {

    /** 无价占位（未定价 ≠ ¥0，对齐 PriceResolver / price_missing 语义）。 */
    public static final String PENDING_PRICING = "PENDING_PRICING";

    /** 聚合维度。 */
    public enum Dimension {
        TEAM, PRODUCT, CUSTOMER, ENVIRONMENT, MODEL, TASK
    }

    /** 单个分桶。 */
    public record Bucket(
            String key,
            long requestCount,
            long totalTokens,
            long promptTokens,
            long completionTokens,
            long nonBillableCount,
            String amount) {
    }

    private final String period;
    private final String dimension;
    private final long totalRequests;
    private final long totalTokens;
    private final long nonBillableRequests;
    private final boolean pricingAvailable;
    private final List<Bucket> buckets;
    private final Bucket unallocated;

    public ShowbackReport(final String period, final String dimension, final long totalRequests,
                          final long totalTokens, final long nonBillableRequests,
                          final boolean pricingAvailable, final List<Bucket> buckets,
                          final Bucket unallocated) {
        this.period = period;
        this.dimension = dimension;
        this.totalRequests = totalRequests;
        this.totalTokens = totalTokens;
        this.nonBillableRequests = nonBillableRequests;
        this.pricingAvailable = pricingAvailable;
        this.buckets = buckets;
        this.unallocated = unallocated;
    }

    @JsonProperty("period")
    public String period() { return period; }
    @JsonProperty("dimension")
    public String dimension() { return dimension; }
    @JsonProperty("totalRequests")
    public long totalRequests() { return totalRequests; }
    @JsonProperty("totalTokens")
    public long totalTokens() { return totalTokens; }
    @JsonProperty("nonBillableRequests")
    public long nonBillableRequests() { return nonBillableRequests; }
    @JsonProperty("pricingAvailable")
    public boolean pricingAvailable() { return pricingAvailable; }
    @JsonProperty("buckets")
    public List<Bucket> buckets() { return buckets; }
    @JsonProperty("unallocated")
    public Bucket unallocated() { return unallocated; }
}
