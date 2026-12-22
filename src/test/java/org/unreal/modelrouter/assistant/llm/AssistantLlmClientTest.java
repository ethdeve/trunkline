/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * AssistantLlmClient self-only 行为单测（loopback 占位符 / model 降级 / 凭证就绪）。
 *
 * <p>只测纯逻辑，不发真实 HTTP；凭证现由服务端系统 key 解析器取回，
 * 本测试用无解析器构造，故 isAvailable 恒 false（纯逻辑不受影响）。</p>
 *
 * @author Trunkline Team
 */
class AssistantLlmClientTest {

    private AssistantConfigService config;
    private AssistantLlmClient client;

    @BeforeEach
    void setUp() {
        config = mock(AssistantConfigService.class);
        client = new AssistantLlmClient(config, new ObjectMapper(), "8080");
        when(config.get(AssistantConfigKeys.LOOPBACK_URL))
                .thenReturn("http://127.0.0.1:${server.port:8080}");
        when(config.get(AssistantConfigKeys.GENERATOR_MODEL)).thenReturn("");
        when(config.get(AssistantConfigKeys.FALLBACK_MODEL)).thenReturn("default-chat");
    }

    @Test
    @DisplayName("base-url 占位符按实际端口替换，不硬编码 8080")
    void baseUrlPlaceholder() {
        assertEquals("http://127.0.0.1:8080", client.resolveBaseUrl());
        when(config.get(AssistantConfigKeys.LOOPBACK_URL))
                .thenReturn("http://127.0.0.1:${server.port}");
        assertEquals("http://127.0.0.1:8080", client.resolveBaseUrl());
    }

    @Test
    @DisplayName("generator-model 显式配置优先于 fallback")
    void generatorModelWins() {
        when(config.get(AssistantConfigKeys.GENERATOR_MODEL)).thenReturn("gpt-x");
        assertEquals("gpt-x", client.resolveModel());
    }

    @Test
    @DisplayName("generator-model 留空诚实降级到 fallback-model")
    void emptyGeneratorFallsBack() {
        assertEquals("default-chat", client.resolveModel());
        when(config.get(AssistantConfigKeys.GENERATOR_MODEL)).thenReturn("  ");
        assertEquals("default-chat", client.resolveModel());
    }

    @Test
    @DisplayName("无凭证解析器时按不可用降级（不再依赖环境变量）")
    void availability() {
        // 3 参兼容构造无解析器 → 凭证不可用 → 降级；环境变量不再影响判定。
        assertFalse(client.isAvailable());
    }

    // ===== ThinkStripper：内联 <think> 思考段剥离（2026-12-19 推理模型污染回答兜底）=====

    private static String feedAll(final AssistantLlmClient.ThinkStripper s, final String... chunks) {
        final List<String> out = new ArrayList<>();
        for (final String c : chunks) {
            out.addAll(s.feed(c));
        }
        out.addAll(s.flush());
        return String.join("", out);
    }

    @Test
    @DisplayName("完整思考段剥离，正文保留")
    void thinkSpanStripped() {
        final AssistantLlmClient.ThinkStripper s = new AssistantLlmClient.ThinkStripper();
        assertEquals("答案正文",
                feedAll(s, "<think>先推理一下", "再核对知识</think>", "答案正文"));
    }

    @Test
    @DisplayName("开闭标签跨 chunk 拆半截不漏不残")
    void splitTagsHandled() {
        final AssistantLlmClient.ThinkStripper s = new AssistantLlmClient.ThinkStripper();
        assertEquals("正文A  正文B",
                feedAll(s, "正文A <thi", "nk>思考中</th", "ink> 正文B"));
    }

    @Test
    @DisplayName("无思考标签的普通文本原样透传")
    void plainTextPassthrough() {
        final AssistantLlmClient.ThinkStripper s = new AssistantLlmClient.ThinkStripper();
        assertEquals("结论：trunkline.savings.guard.min-saving-ratio 调大后更保守。",
                feedAll(s, "结论：", "trunkline.savings.guard.min-saving-ratio 调大后更保守。"));
    }

    @Test
    @DisplayName("未闭合的思考段到流末也不泄漏")
    void unclosedThinkNotLeaked() {
        final AssistantLlmClient.ThinkStripper s = new AssistantLlmClient.ThinkStripper();
        assertEquals("正文", feedAll(s, "正文<think>思考到流结束也没闭合"));
    }

    @Test
    @DisplayName("多个思考段连续出现全部剥离")
    void multipleThinkSpans() {
        final AssistantLlmClient.ThinkStripper s = new AssistantLlmClient.ThinkStripper();
        assertEquals("甲乙",
                feedAll(s, "<think>一</think>甲<think>二</think>乙"));
    }

    @Test
    @DisplayName("截图识别：空图或超限图片直接返回空串，不发 LLM 请求")
    void recognizeImageRejectsInvalidInput() {
        assertEquals("", client.recognizeImage("", "admin").block());
        assertEquals("", client.recognizeImage(null, "admin").block());
        assertEquals("", client.recognizeImage("data:image/png;base64," + "x".repeat(2_800_001), "admin")
                .block());
    }
}
