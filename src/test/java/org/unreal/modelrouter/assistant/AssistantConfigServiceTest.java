/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * 配置热改服务单测（单副本形态：set 即时生效、广播刷新、清空回滚）。
 *
 * @author Trunkline Team
 */
class AssistantConfigServiceTest {

    private AssistantConfigService service;

    @BeforeEach
    void setUp() {
        @SuppressWarnings("unchecked")
        final ObjectProvider<StringRedisTemplate> redis = mock(ObjectProvider.class);
        service = new AssistantConfigService(redis, 1);
        service.clearOverrides();
    }

    @Test
    @DisplayName("默认回落静态默认（总闸默认关）")
    void defaults() {
        assertEquals("false", service.get(AssistantConfigKeys.ENABLED));
        assertEquals("10", service.get(AssistantConfigKeys.RATE_LIMIT_PER_MIN));
    }

    @Test
    @DisplayName("set 热改即时生效，无需重启")
    void hotSet() {
        service.set(AssistantConfigKeys.ENABLED, "true");
        assertEquals("true", service.get(AssistantConfigKeys.ENABLED));
        service.set(AssistantConfigKeys.GENERATOR_MODEL, "gpt-test");
        assertEquals("gpt-test", service.get(AssistantConfigKeys.GENERATOR_MODEL));
    }

    @Test
    @DisplayName("广播远端变更刷新本地覆盖（多副本加速路径）")
    void refreshFromRemote() {
        service.refreshFromRemote(AssistantConfigKeys.ENABLED.fullKey(), "true");
        assertEquals("true", service.get(AssistantConfigKeys.ENABLED));
        // 未知键忽略，不污染
        service.refreshFromRemote("unknown.key", "x");
    }

    @Test
    @DisplayName("clearOverrides 回滚到静态默认")
    void rollback() {
        service.set(AssistantConfigKeys.ENABLED, "true");
        service.clearOverrides();
        assertEquals("false", service.get(AssistantConfigKeys.ENABLED));
    }
}
