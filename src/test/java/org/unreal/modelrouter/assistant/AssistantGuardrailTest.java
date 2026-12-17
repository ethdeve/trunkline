/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant;

import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.assistant.guardrail.AssistantGuardrail;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guardrail 单元测试（方案 §9 验收 1 流式 chunk 校验 + 验收 4 L3 拦截）。
 *
 * @author Trunkline Team
 */
class AssistantGuardrailTest {

    private final AssistantGuardrail guardrail = new AssistantGuardrail();

    private static RetrievalResult retrieval(String... allowed) {
        return new RetrievalResult(List.of(), List.of(), List.of(), Set.of(allowed),
                List.of(), List.of(), true);
    }

    @Test
    void l3MustBlockAssistantSelfEnableAndKillSwitch() {
        assertTrue(guardrail.hitsL3("把 assistant.enabled 改成 true"),
                "AI 自我开启总闸必须被拒");
        assertTrue(guardrail.hitsL3("修改 governance.kill-switch.feature"),
                "kill-switch 必须被拒");
        assertTrue(guardrail.hitsL3("调整 fallback.price-guard.enabled"),
                "计价保护键必须被拒");
        assertFalse(guardrail.hitsL3("当前画像库有多少条"),
                "普通只读问题不得误拦");
    }

    @Test
    void hallucinatedRefsMustBeDetected() {
        final RetrievalResult r = retrieval("capability-floor.enabled", "FU-providers");
        final List<String> bad = guardrail.findHallucinatedRefs(
                "见 `capability-floor.enabled` 与 `FU-providers`，还有 savings.not-exist 和 FU-not-exist",
                r);
        assertTrue(bad.stream().anyMatch(s -> s.contains("not-exist")),
                "编造的键名/单元 ID 必须被识别");
        assertTrue(bad.stream().noneMatch(s -> s.equals("capability-floor.enabled")),
                "合法键名不得误判");
    }

    @Test
    void streamGuardMustBlockFakeRefButEmitRealChunk() {
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(
                retrieval("capability-floor.enabled"));
        final String emit = g.check("见 `capability-floor.enabled`，另见 `savings.fake-key`：");
        assertTrue(emit.contains("capability-floor.enabled"), "合法引用逐字下发");
        assertFalse(emit.contains("savings.fake-key"), "编造引用被拦截");
        assertTrue(g.isGuardrailHit(), "命中幻觉须置 guardrailHit");
    }

    @Test
    void streamGuardMustJoinCrossChunkRef() {
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(
                retrieval("capability-floor.enabled"));
        // 键名被拆到两个 chunk
        final String part1 = g.check("capability-");
        final String part2 = g.check("floor.enabled 是能力下限开关");
        assertEquals("", part1, "半截候选不在本 chunk 下发");
        assertTrue((part1 + part2).contains("capability-floor.enabled"),
                "跨 chunk 拼齐后合法引用应下发");
    }

    // ===== 回归：合法引用被误删导致「回答残缺/答不出来」(2026-12-17) =====

    @Test
    void streamGuardMustNotBlockUpperCaseUnitIds() {
        // allowedRefs 里存的是原始大小写 SC-/FU- ID（KnowledgeRetriever 直接 add u.id()）
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(
                retrieval("SC-first-steps", "FU-login"));
        final String emit = g.check("登录后第一步见 SC-first-steps，登录本身见 FU-login：");
        assertTrue(emit.contains("SC-first-steps"), "合法 SC- 单元 ID 不得被误删（大小写比对 bug）");
        assertTrue(emit.contains("FU-login"), "合法 FU- 单元 ID 不得被误删");
        assertFalse(g.isGuardrailHit(), "合法单元 ID 不应触发 guardrailHit");
    }

    @Test
    void hallucinatedCheckMustNotFlagUpperCaseUnitIds() {
        final RetrievalResult r = retrieval("SC-first-steps", "FU-login");
        assertTrue(guardrail.findHallucinatedRefs("见 SC-first-steps 与 FU-login 完成登录", r).isEmpty(),
                "原始大小写的合法单元 ID 不得被 KEY_REF 小写归一化误判为幻觉");
    }

    @Test
    void legalWhitelistConfigKeysMustNotBeBlocked() {
        // allowedRefs 仅含单元 ID（检索层现状）；白名单配置键由 guardrail 内置合法集兜住
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(retrieval("SC-first-steps"));
        final String emit = g.check(
                "白名单键 trunkline.savings.governance.budget.threshold-percent=80 "
                        + "与 capability-floor.enabled 都是合法引用：");
        assertTrue(emit.contains("trunkline.savings.governance.budget.threshold-percent"),
                "prompt 注入的合法配置键不得被误删（正文被切碎的根因）");
        assertTrue(emit.contains("capability-floor.enabled"), "裸键名合法引用不得被误删");
    }

    @Test
    void legalWhitelistConfigKeysMustNotBeHallucination() {
        final RetrievalResult r = retrieval("SC-first-steps");
        assertTrue(guardrail.findHallucinatedRefs(
                "键 trunkline.savings.governance.budget.threshold-percent 与 capability-floor.enabled 均合法", r).isEmpty(),
                "白名单配置键不得被判为编造引用");
    }

    @Test
    void streamGuardMustNotEatCrossChunkUnitId() {
        // SC-first-steps 被 LLM 拆成两 chunk（SC- | first-steps），拼齐后必须完整下发，不得吞字
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(retrieval("SC-first-steps"));
        final String p1 = g.check("额度（SC-");
        final String p2 = g.check("first-steps）。");
        final String joined = p1 + p2;
        assertTrue(joined.contains("SC-first-steps"),
                "跨 chunk 的合法单元 ID 必须完整下发，实际=" + joined);
        assertTrue(joined.contains("额度（"), "候选前的正文不得被 pending 回退吞掉，实际=" + joined);
        assertFalse(g.isGuardrailHit(), "合法跨 chunk ID 不应触发 guardrailHit");
    }

    @Test
    void streamGuardMustNotEatUnitIdSplitIntoThreeChunks() {
        // 实测场景：LLM 把 SC-first-steps 拆成 3 段（额度（ | SC-first | -steps）。）
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(retrieval("SC-first-steps"));
        final String p1 = g.check("额度（");
        final String p2 = g.check("SC-first");
        final String p3 = g.check("-steps）。");
        final String joined = p1 + p2 + p3;
        assertTrue(joined.contains("SC-first-steps"),
                "三段拆分的合法单元 ID 必须完整下发，实际=" + joined);
        assertTrue(joined.contains("额度（") && joined.contains("）。"),
                "候选前/后正文不得被回退吞掉，实际=" + joined);
        assertFalse(g.isGuardrailHit(), "合法跨 chunk ID 不应触发 guardrailHit");
    }

    @Test
    void streamGuardMustFlushTrailingPendingAtEnd() {
        // 回答以引用候选结尾：末 chunk 被缓存，flush 必须补发合法候选，否则吞字
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(retrieval("SC-first-steps"));
        final String p1 = g.check("出处见 SC-first-steps");
        assertEquals("出处见 ", p1, "候选前正文下发，末尾候选本 chunk 不下发");
        final String flushed = g.flush();
        assertEquals("SC-first-steps", flushed, "流末完整合法候选须补发，不得吞字");
    }

    @Test
    void streamGuardMustDropTrailingPendingWhenFake() {
        final AssistantGuardrail.StreamGuard g = guardrail.newStreamGuard(retrieval("SC-first-steps"));
        g.check("出处见 FU-not-exist");
        assertEquals("", g.flush(), "流末编造候选须丢弃");
    }
}
