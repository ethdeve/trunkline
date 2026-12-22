/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.core;

import java.util.List;

/**
 * P1 多轮上下文单元（方案 §4.5）。
 *
 * <p><b>硬约束</b>：只带用户问题文本与已命中单元 ID，<b>不带答案正文</b>——
 * 正文若回传，下一轮 prompt 会把上一轮的企业版口径当成上下文，绕过 OSS 形态过滤。
 * 单元 ID 在服务端每轮重新过 {@code retrieveByIds()} 的角色/形态过滤，
 * 历史轮命中过企业版单元不会让 OSS 用户拿到正文。</p>
 *
 * @param question 该轮用户问题（仅意图，不含回答）
 * @param unitIds  该轮命中的单元 ID（服务端白名单校验 + 重新过滤）
 */
public record ConversationTurn(String question, List<String> unitIds) {

    public ConversationTurn {
        unitIds = unitIds == null ? List.of() : List.copyOf(unitIds);
    }

    /** 空上下文单例：旧客户端不传 context 时的默认值。 */
    public static final ConversationTurn EMPTY = new ConversationTurn("", List.of());

    /** 服务端限流：最多回溯 3 轮、每轮最多 3 个 ID。 */
    public static final int MAX_TURNS = 3;
    public static final int MAX_IDS_PER_TURN = 3;
}
