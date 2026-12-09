/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.dto;

import java.util.List;

/**
 * 配额触顶预测响应（v0.3.0「看得更清」V0-3，v1.1 统一为单一形状）。
 *
 * <p>统一形状：无论命中哪类边界，{@code items} 与 {@code reason} 同返回——
 * {@code reason != null} 时 {@code items} 恒为空列表，前端据 reason 渲染
 * 「账本未启用 / Key 不存在 / 无账本数据」占位，不猜测其他语义。</p>
 *
 * @param items 预测条目（每窗口最多两条：REQUESTS + TOKENS，MINUTE 只有 REQUESTS）
 * @param reason 顶层边界说明；正常预测为 {@code null}，取值
 *                {@code LEDGER_DISABLED | API_KEY_NOT_FOUND | NO_USAGE}
 * @author Trunkline Team
 * @modified Trunkline Team
 */
public record QuotaForecastResponse(List<QuotaForecastItem> items, String reason) {
}
