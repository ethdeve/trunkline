/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

import java.math.BigDecimal;

/**
 * S4 净节省判定结果（T4.2）.
 *
 * @param allowed         是否允许换模型
 * @param reason          判定原因（RULE_DENY / PRICE_UNAVAILABLE / NET_LOSS / COST_RATIO_EXCEEDED / ALLOW）
 * @param estimatedSaving 估算净节省（¥），拒绝时可为 null
 * @param paybackTurns    回本轮数
 * @param priceSource     价格来源（PriceDetail.mode），无价时 null
 * @author Trunkline Team
 */
public record NetSavingDecision(boolean allowed, String reason, BigDecimal estimatedSaving,
                                int paybackTurns, String priceSource) {

    public static NetSavingDecision allow(final BigDecimal saving, final int payback, final String source) {
        return new NetSavingDecision(true, "ALLOW", saving, payback, source);
    }

    public static NetSavingDecision deny(final String reason) {
        return new NetSavingDecision(false, reason, null, 0, null);
    }
}
