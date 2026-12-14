/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import java.math.BigDecimal;
import java.util.Map;

/**
 * S8 省钱归因报表（T4.10）——与 Showback 的「花了多少」并列，不混算.
 *
 * @param year                 统计年
 * @param month                统计月
 * @param totalRequests        窗口内总请求数
 * @param appliedRequests      应用了节省的请求数（换模型/缓存命中）
 * @param pricedRequests       已出金额的请求数
 * @param pendingRequests      待定价请求数（有节省动作但无价）
 * @param totalSavedAmount     节省总额（未定价不计入，null=全待定价）
 * @param displayAmount        统一展示串（待定价 / ¥x.xx）
 * @param savedByRoutedModel   按实际模型汇总的节省额
 * @author Trunkline Team
 */
public record SavingsAttributionReport(int year, int month,
                                       long totalRequests, long appliedRequests,
                                       long pricedRequests, long pendingRequests,
                                       BigDecimal totalSavedAmount, String displayAmount,
                                       Map<String, BigDecimal> savedByRoutedModel) {
}
