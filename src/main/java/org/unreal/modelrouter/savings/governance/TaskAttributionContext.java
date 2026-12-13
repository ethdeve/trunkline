/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

/**
 * 任务级归因标签（《节降成本·开发落地方案》T0.1 / G1）。
 *
 * <p>把一次请求的业务归属（任务 / 业务线 / 功能 / 成本中心）贯穿上下文并写入账本，
 * 使成本可按任务拆分。四个字段全部可空：调用方未注入时 {@link #empty()} 表示无归因，
 * 账本四列写 null、审计 metadata 不追加标签键。</p>
 *
 * <p>取值来源：请求入口 Filter 从 header（{@code X-Task-Id} / {@code X-Business-Line} /
 * {@code X-Feature}）取前三项，成本中心由企业侧 SSO 组织属性解析后注入（OSS 侧恒 null）。</p>
 *
 * @author Trunkline Team
 */
public record TaskAttributionContext(
        String taskId,
        String businessLine,
        String feature,
        String costCenter) {

    /** 无归因标签（四字段全 null）。 */
    public static TaskAttributionContext empty() {
        return new TaskAttributionContext(null, null, null, null);
    }

    /** 是否完全无归因（四字段均空白）。 */
    public boolean isEmpty() {
        return isBlank(taskId) && isBlank(businessLine) && isBlank(feature) && isBlank(costCenter);
    }

    private static boolean isBlank(final String s) {
        return s == null || s.isBlank();
    }
}
