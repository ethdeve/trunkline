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
import org.unreal.modelrouter.assistant.llm.AssistantLlmClient.Completion;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeHit;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever.CatalogEntry;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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

    @Test
    @DisplayName("字面命中短路：不得触发 LLM 意图路由（零额外延迟）")
    void literalHitSkipsRoute() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(retrievalWithHits());
        when(llm.isAvailable()).thenReturn(true);
        when(llm.stream(any(), anyInt(), anyString())).thenReturn(Flux.just("基于知识库的回答。"));

        orchestrator.stream("最低省钱比例调大会怎样", "config-qa", "admin", "admin", true, true)
                .collectList().block(java.time.Duration.ofSeconds(5));

        verify(llm, never()).complete(any(), anyInt(), anyString());
    }

    @Test
    @DisplayName("未命中触发 LLM 意图路由：从功能清单选 ID 后生成回答")
    void routeOnLiteralMiss() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(RetrievalResult.empty());
        when(llm.isAvailable()).thenReturn(true);
        when(retriever.catalog(anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(List.of(new CatalogEntry("FU-settings-tenants", "租户管理", "系统 → 租户管理")));
        when(retriever.unitIds()).thenReturn(Set.of("FU-settings-tenants"));
        when(llm.complete(any(), anyInt(), anyString()))
                .thenReturn(Mono.just(new Completion("[\"FU-settings-tenants\"]", 12)));
        when(retriever.retrieveByIds(any(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(retrievalWithHits());
        when(llm.stream(any(), anyInt(), anyString())).thenReturn(Flux.just("路由后基于知识库的回答。"));

        final List<StreamEvent> frames = orchestrator
                .stream("租户怎么添加", "config-qa", "admin", "admin", true, true)
                .collectList().block(java.time.Duration.ofSeconds(5));

        verify(retriever).retrieveByIds(any(), anyString(), anyBoolean(), anyBoolean());
        assertEquals("路由后基于知识库的回答。", frames.get(0).text());
    }

    @Test
    @DisplayName("意图路由输出幻觉 ID：白名单校验后忽略，不污染检索")
    void routeHallucinatedIdsIgnored() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(RetrievalResult.empty());
        when(llm.isAvailable()).thenReturn(true);
        when(retriever.catalog(anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(List.of(new CatalogEntry("FU-settings-tenants", "租户管理", "系统 → 租户管理")));
        when(retriever.unitIds()).thenReturn(Set.of("FU-settings-tenants"));
        when(llm.complete(any(), anyInt(), anyString()))
                .thenReturn(Mono.just(new Completion("[\"FU-does-not-exist\"]", 8)));
        when(retriever.suggest(anyString(), anyString(), anyBoolean(), anyBoolean())).thenReturn(List.of());

        final List<StreamEvent> frames = orchestrator
                .stream("租户怎么添加", "config-qa", "admin", "admin", true, true)
                .collectList().block(java.time.Duration.ofSeconds(5));

        verify(retriever, never()).retrieveByIds(any(), anyString(), anyBoolean(), anyBoolean());
        assertTrue(frames.get(0).text().contains("知识库未覆盖"));
    }

    @Test
    @DisplayName("兜底清单：未命中给出候选功能名与菜单路径，不再甩「换个说法」")
    void noHitOffersCandidateMenu() {
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(RetrievalResult.empty());
        when(retriever.suggest(anyString(), anyString(), anyBoolean(), anyBoolean()))
                .thenReturn(List.of(new CatalogEntry("FU-settings-tenants", "租户管理", "系统 → 租户管理")));

        final List<StreamEvent> frames = orchestrator
                .stream("租户怎么添加", "config-qa", "admin", "admin", true, true)
                .collectList().block(java.time.Duration.ofSeconds(5));

        assertTrue(frames.get(0).text().contains("租户管理"));
        assertTrue(frames.get(0).text().contains("系统 → 租户管理"));
        assertTrue(frames.get(0).text().contains("你可能想找"));
    }

    @Test
    @DisplayName("越界主格（旁支已剪枝）走形态/角色口径，不降级成未覆盖")
    void filteredOnlyGoesDenied() {
        final RetrievalResult filtered = new RetrievalResult(List.of(),
                List.of("FU-settings-tenants"),
                List.of("这是企业版专属功能，当前 OSS 形态不可用，需企业版 license。"),
                Set.of(), List.of(), List.of(), false);
        when(retriever.retrieve(anyString(), anyString(), anyBoolean(), anyBoolean())).thenReturn(filtered);

        final List<StreamEvent> frames = orchestrator
                .stream("租户怎么添加", "config-qa", "admin", "admin", true, false)
                .collectList().block(java.time.Duration.ofSeconds(5));

        assertEquals(2, frames.size());
        assertTrue(frames.get(0).text().contains("企业版专属"),
                "越界主格须给形态口径，实际：" + frames.get(0).text());
    }

    @Test
    @DisplayName("受限 ID 解析：只认白名单内单元，最多采信 3 个")
    void extractUnitIdsHonorsWhitelist() {
        final List<String> ids = AssistantOrchestrator.extractUnitIds(
                "[\"FU-a\",\"FU-b\",\"FU-c\",\"FU-d\",\"FU-evil\"]",
                Set.of("FU-a", "FU-b", "FU-c", "FU-d"));
        assertEquals(List.of("FU-a", "FU-b", "FU-c"), ids);
    }
}
