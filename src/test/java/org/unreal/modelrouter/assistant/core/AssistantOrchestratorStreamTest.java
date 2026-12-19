/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.unreal.modelrouter.assistant.audit.AssistantAuditService;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;
import org.unreal.modelrouter.assistant.core.AssistantOrchestrator.StreamEvent;
import org.unreal.modelrouter.assistant.guardrail.AssistantGuardrail;
import org.unreal.modelrouter.assistant.llm.AssistantLlmClient;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeHit;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.auth.sanitization.SanitizationService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 流式问答编排回归（2026-12-19 现场缺陷）：LLM 流正常结束但零正文时
 * 必须兜底一条 chunk——否则流只含 meta+done，前端空文本消息永远停在
 * 「正在检索并生成…」。同时覆盖正常 chunk 透传与空检索兜底。
 *
 * @author Trunkline Team
 */
class AssistantOrchestratorStreamTest {

    private KnowledgeRetriever retriever;
    private AssistantLlmClient llm;
    private AssistantAuditService audit;
    private AssistantConfigService config;
    private SavingsConfigService savings;
    private SanitizationService sanitization;
    private AssistantOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        retriever = mock(KnowledgeRetriever.class);
        llm = mock(AssistantLlmClient.class);
        audit = mock(AssistantAuditService.class);
        config = mock(AssistantConfigService.class);
        savings = mock(SavingsConfigService.class);
        sanitization = mock(SanitizationService.class);
        orchestrator = new AssistantOrchestrator(retriever, llm, new AssistantGuardrail(),
                audit, config, savings, sanitization);
        when(config.getInt(Mockito.any())).thenReturn(4000);
        when(config.get(Mockito.any(AssistantConfigKeys.ConfigKey.class))).thenReturn("test-value");
        when(config.get(anyString())).thenReturn("test-value");
        when(savings.get(anyString())).thenReturn("80");
        when(sanitization.sanitizeForStorage(anyString(), anyString()))
                .thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(audit.record(any(), anyString(), any(), any(), anyInt(), anyLong(), anyBoolean(),
                anyString(), any(), any(), anyString())).thenReturn(Mono.empty());
    }

    private RetrievalResult retrievalWithHits() {
        final KnowledgeHit hit = new KnowledgeHit("FU-savings-keys", "节降配置键",
                "系统 → 全局配置 → 节降", List.of("ops", "admin"), "global", "deny-user", "",
                "正文：最低省钱比例语义说明。", 100, false);
        return new RetrievalResult(List.of(hit), List.of(), List.of(),
                Set.of("trunkline.savings.guard.min-saving-ratio"), List.of(), List.of(), false);
    }

    @Test
    @DisplayName("LLM 流零正文完成时必须兜底一条 chunk（推理模型思考耗尽 max_tokens 场景）")
    void zeroChunkStreamEmitsFallback() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(retrievalWithHits());
        when(llm.stream(any(), anyInt(), anyString())).thenReturn(Flux.empty());

        final List<StreamEvent> frames = orchestrator
                .stream("把最低省钱比例调大会有什么影响", "config-qa", "admin", "admin", true, true)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));

        assertEquals(2, frames.size(), "应恰好一条兜底 chunk + 一条 meta");
        assertEquals("chunk", frames.get(0).type());
        assertTrue(frames.get(0).text().contains("没有返回有效回答"),
                "零正文流必须兜底可读文案，实际：" + frames.get(0).text());
        assertEquals("meta", frames.get(1).type());
    }

    @Test
    @DisplayName("正常正文 chunk 原样透传（guardrail 未命中）")
    void normalChunksPassThrough() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(retrievalWithHits());
        when(llm.stream(any(), anyInt(), anyString()))
                .thenReturn(Flux.just("结论：这是基于知识库的正文。", "第二条补充。"));

        final List<StreamEvent> frames = orchestrator
                .stream("问题", "config-qa", "admin", "admin", true, true)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));

        assertEquals(3, frames.size());
        assertEquals("结论：这是基于知识库的正文。", frames.get(0).text());
        assertEquals("第二条补充。", frames.get(1).text());
        assertEquals("meta", frames.get(2).type());
    }

    @Test
    @DisplayName("检索零命中：非流式路径直接给 no-hit 兜底文案")
    void emptyRetrievalFallsBack() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(RetrievalResult.empty());

        final List<StreamEvent> frames = orchestrator
                .stream("问题", "config-qa", "admin", "admin", true, true)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));

        assertEquals(2, frames.size());
        assertEquals("chunk", frames.get(0).type());
        assertTrue(frames.get(0).text().contains("知识库未覆盖"));
        assertEquals("meta", frames.get(1).type());
    }

    @Test
    @DisplayName("qa-max-output-tokens 默认 4000：给推理模型思考后的正文留预算")
    void qaMaxTokensDefault() {
        assertEquals("4000", AssistantConfigKeys.QA_MAX_OUTPUT_TOKENS.defaultValue());
    }
}
