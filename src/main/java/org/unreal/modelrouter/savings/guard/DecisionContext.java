/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

import java.util.Map;

/**
 * S4 决策上下文（T4.2）——换模型判定的全部输入，一次同步段构造、就地传递.
 *
 * <p><b>字段来源</b>（方案 v1.4 订正）：{@code tenantId} ← TenantContextHolder.currentTenantId()
 * 回落 default；token 三项 ← 厂商 usage（缓存命中 token 走 metadata.cacheTokens 口径）；
 * {@code headers} ← 请求头；{@code taskType} ← T0.1 任务归因标签；
 * {@code remainingTurns/cacheRebuildCount} ← 会话状态采集（步骤二启用，步骤一为 null 时
 * 规则3 ABSTAIN）。避免 ThreadLocal 跨线程丢失。</p>
 *
 * @author Trunkline Team
 */
public record DecisionContext(String tenantId, String modelA, String modelB,
                              long promptTokens, long cachedTokens, long completionTokens,
                              Integer remainingTurns, Integer cacheRebuildCount,
                              String taskType, Map<String, String> headers) {

    /** 简化构造：无会话状态（步骤一）与无归因标签。 */
    public static DecisionContext of(final String tenantId, final String modelA, final String modelB,
                                     final long promptTokens, final long cachedTokens,
                                     final long completionTokens) {
        return new DecisionContext(tenantId == null ? "default" : tenantId, modelA, modelB,
                promptTokens, cachedTokens, completionTokens, null, null, null, Map.of());
    }
}
