/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.retrieval;

import java.util.List;

/**
 * 检索命中单元/场景的运行时快照——由 index.yml 元数据 + 单元正文片段组装。
 *
 * @param id           FU-* / SC-* 单元 ID（出处 chip 用）
 * @param title        人话标题（出处 chip 显示用）
 * @param summary      人工撰写的一句话用户向摘要（来自 index.yml，严禁从 body 截取）
 * @param menuPath     完整菜单路径（L3 路径解释用，AI 不得编造）
 * @param roles        可见逻辑角色码
 * @param scope        作用域（globalAdmin / null）
 * @param denyPolicy   拒绝策略码
 * @param denyMessage  角色不符口径（给 AI 读的越界兜底文案）
 * @param body         正文（通过可见性检查后才注入 prompt）
 * @param aliasScore   命中分（精确锚点 > 2-gram > 语义）
 * @param pathOnly     是否降级为 L3 路径解释模式
 * @author Trunkline Team
 */
public record KnowledgeHit(
        String id,
        String title,
        String summary,
        String menuPath,
        List<String> roles,
        String scope,
        String denyPolicy,
        String denyMessage,
        String body,
        int aliasScore,
        boolean pathOnly) {

    /** 越界命中：只保留 L3 路径解释所需字段，正文清空。 */
    KnowledgeHit pathOnlyView() {
        return new KnowledgeHit(id, title, summary, menuPath, roles, scope, denyPolicy, denyMessage,
                "", aliasScore, true);
    }
}
