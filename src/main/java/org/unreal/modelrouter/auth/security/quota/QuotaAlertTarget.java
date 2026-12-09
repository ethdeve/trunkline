/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.quota;

/**
 * 配额告警判定目标：维度 + 对象标识 + 限额 + 告警阈值（QA-1）。
 *
 * @param dimension  账本维度（已含租户，由调用方按对象类型显式构造）
 * @param targetType 对象类型：API_KEY / VIRTUAL_MODEL / MODEL
 * @param targetId   对象标识：keyId / 池名 / 模型名
 * @param limits     限额集合
 * @param threshold  告警阈值（0~1）
 * @author Trunkline Team
 */
public record QuotaAlertTarget(QuotaDimension dimension,
                               String targetType,
                               String targetId,
                               QuotaLimitSet limits,
                               double threshold) {
}
