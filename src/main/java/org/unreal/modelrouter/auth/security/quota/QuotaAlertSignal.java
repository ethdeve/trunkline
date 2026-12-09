/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.quota;

/**
 * 配额告警触发信号：一个目标 × 一个窗口 × 一个指标（QA-1）。
 *
 * @param targetType  对象类型
 * @param targetId    对象标识
 * @param tenant      归属租户（取自维度，供 dedupKey 租户段；落库不做独立展示字段）
 * @param window      窗口名（HOUR/DAY/MONTH）
 * @param metric      指标名（REQUESTS/TOKENS）
 * @param used        已用量
 * @param limit       限额
 * @param usedPercent 已用百分比（0~100+）
 * @param threshold   告警阈值（0~1）
 * @param critical    是否已触顶（used >= limit）
 * @author Trunkline Team
 */
public record QuotaAlertSignal(String targetType,
                               String targetId,
                               String tenant,
                               String window,
                               String metric,
                               long used,
                               long limit,
                               double usedPercent,
                               double threshold,
                               boolean critical) {
}
