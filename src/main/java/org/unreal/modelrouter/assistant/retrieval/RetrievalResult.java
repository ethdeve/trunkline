/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.retrieval;

import java.util.List;
import java.util.Set;

/**
 * 一次检索的完整结果——检索器输出给 AssistantOrchestrator / Guardrail 的唯一契约。
 *
 * @param visibleHits      通过角色/作用域/形态过滤、可进 prompt 的命中
 * @param filteredIds      命中但被过滤剔除的单元 ID（越界命中，走不同兜底）
 * @param filteredMessages 被过滤单元的「角色不符口径」文案（指路用）
 * @param allowedRefs      合法引用集合（可见命中 ID + 命中的配置键名）——Guardrail 固定集
 * @param expandedIds      经关系边一跳扩展追加的单元 ID
 * @param glossaryTerms    本次命中涉及的术语人话解释（表达层注入）
 * @param hit              是否命中（精确锚点 / 2-gram≥2 / 语义≥阈值 之一）
 * @author Trunkline Team
 */
public record RetrievalResult(
        List<KnowledgeHit> visibleHits,
        List<String> filteredIds,
        List<String> filteredMessages,
        Set<String> allowedRefs,
        List<String> expandedIds,
        List<String> glossaryTerms,
        boolean hit) {

    public static RetrievalResult empty() {
        return new RetrievalResult(List.of(), List.of(), List.of(), Set.of(),
                List.of(), List.of(), false);
    }
}
