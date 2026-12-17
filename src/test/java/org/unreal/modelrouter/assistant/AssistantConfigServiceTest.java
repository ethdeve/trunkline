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
import org.unreal.modelrouter.persistence.store.RuntimeConfigStore;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 配置热改服务单测（单副本形态：set 即时生效、广播刷新、清空回滚 + DB 兜底层）。
 *
 * @author Trunkline Team
 */
class AssistantConfigServiceTest {

    private AssistantConfigService service;
    private RuntimeConfigStore store;

    @BeforeEach
    void setUp() {
        @SuppressWarnings("unchecked")
        final ObjectProvider<StringRedisTemplate> redis = mock(ObjectProvider.class);
        store = mock(RuntimeConfigStore.class);
        when(store.loadAll()).thenReturn(Map.of());
        service = new AssistantConfigService(redis, 1, store);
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
        verify(store, atLeastOnce()).deleteByPrefix(RuntimeConfigStore.ASSISTANT_PREFIX);
    }

    @Test
    @DisplayName("单副本 set 写 DB 兜底层（带 updatedBy）")
    void singleSetPersistsToDb() {
        service.set(AssistantConfigKeys.ENABLED, "true", "admin");
        verify(store).save(eq(AssistantConfigKeys.ENABLED.fullKey()), eq("true"), eq("admin"));
    }

    @Test
    @DisplayName("单副本 DB 写失败 → 热改整体拒绝、内存不留半态（D1）")
    void dbFailureRejectsHotChange() {
        doThrow(new RuntimeException("db down")).when(store)
                .save(eq(AssistantConfigKeys.ENABLED.fullKey()), any(), any());
        assertThrows(RuntimeException.class,
                () -> service.set(AssistantConfigKeys.ENABLED, "true", "admin"));
        assertEquals("false", service.get(AssistantConfigKeys.ENABLED), "DB 失败后内存不得半态生效");
    }

    @Test
    @DisplayName("启动 DB 加载：热改值灌入 overrides，非本域键忽略")
    void loadFromDbFillsOverrides() {
        final Map<String, String> rows = new LinkedHashMap<>();
        rows.put(AssistantConfigKeys.ENABLED.fullKey(), "true");
        rows.put(AssistantConfigKeys.RATE_LIMIT_PER_MIN.fullKey(), "20");
        rows.put("quota.hot", "{\"enabled\":true}"); // 非 assistant 域，须忽略
        when(store.loadAll()).thenReturn(rows);

        service.loadFromDb();

        assertEquals("true", service.get(AssistantConfigKeys.ENABLED));
        assertEquals("20", service.get(AssistantConfigKeys.RATE_LIMIT_PER_MIN));
    }

    @Test
    @DisplayName("启动读库异常 fail-soft：保持静态默认、不抛")
    void loadFromDbFailSoft() {
        when(store.loadAll()).thenThrow(new RuntimeException("db down"));
        service.loadFromDb();
        assertEquals("false", service.get(AssistantConfigKeys.ENABLED));
    }
}
