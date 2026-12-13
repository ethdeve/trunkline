/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.attribution;

import java.math.BigDecimal;

/**
 * S8 用账快照（T4.10）——SavingCalculator 的输入载体.
 *
 * <p>OSS 只定义载荷结构；企业版从 token_usage/账本/价表组装本快照并注入
 * {@link SavingCalculator} 实现算节省金额。社区版无价 → 金额标"待定价"（null），
 * 绝不写 ¥0（对齐 O2 未定价≠¥0）。</p>
 *
 * @author Trunkline Team
 */
public record UsageSnapshot(String tenantId, String logicalModel, String routedModel,
                            long promptTokens, long completionTokens, long cachedTokens,
                            String pricingMode, BigDecimal baselineCost, BigDecimal actualCost,
                            BigDecimal switchPenalty, int retryCount) {
}
