/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 记账入口系统 key 隔离单测：助手系统 key 的用量不写普通 token_usage。
 */
class TokenUsageRecorderSystemKeyTest {

    private static final String SYSTEM_KEY_ID = "system-assistant-default";
    private static final String NORMAL_KEY_ID = "key-normal";

    private final AtomicInteger recordCalls = new AtomicInteger();
    private TokenUsageService service;
    private ApiKeyService apiKeyService;
    private TokenUsageRecorder recorder;

    @BeforeEach
    void setUp() {
        service = new TokenUsageService(null, null, null) {
            @Override
            public void recordTokenUsage(final TokenUsageRecordDTO record) {
                recordCalls.incrementAndGet();
            }
        };
        apiKeyService = mock(ApiKeyService.class);
        @SuppressWarnings("unchecked")
        final ObjectProvider<ApiKeyService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(apiKeyService);
        recorder = new TokenUsageRecorder(service, provider);
    }

    private void record(final String apiKeyId) {
        recorder.recordTokenUsageNoAuth(
                "CHAT", "gpt-4", "openai", "instance-1", null,
                10L, 20L, 30L, "trace-1", "1.2.3.4",
                true, null, null, null,
                "team-a", "holder", apiKeyId);
    }

    @Test
    @DisplayName("系统 key 用量跳过普通账单落库")
    void systemKeySkipped() {
        when(apiKeyService.isSystemKey(SYSTEM_KEY_ID)).thenReturn(true);
        record(SYSTEM_KEY_ID);
        assertEquals(0, recordCalls.get(), "助手消耗不得进普通 token_usage");
    }

    @Test
    @DisplayName("普通 key 用量照常落库")
    void normalKeyRecorded() {
        when(apiKeyService.isSystemKey(NORMAL_KEY_ID)).thenReturn(false);
        record(NORMAL_KEY_ID);
        assertEquals(1, recordCalls.get(), "普通用量不受影响");
    }

    @Test
    @DisplayName("无 apiKeyId 的用量照常落库")
    void noKeyRecorded() {
        record(null);
        assertEquals(1, recordCalls.get(), "无密钥调用不受影响");
    }
}
