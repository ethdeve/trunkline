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
}
