/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.persistence.jpa.entity.RuntimeConfigEntity;
import org.unreal.modelrouter.persistence.jpa.repository.RuntimeConfigRepository;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 运行时配置 DB 兜底层门面单测：白名单守卫、异常映射、CRUD（V20）。
 *
 * @author Trunkline Team
 */
class RuntimeConfigStoreTest {

    private RuntimeConfigRepository repository;
    private RuntimeConfigStore store;

    @BeforeEach
    void setUp() {
        repository = mock(RuntimeConfigRepository.class);
        store = new RuntimeConfigStore(repository, "");
    }

    @Test
    @DisplayName("默认白名单放行四个已知域前缀")
    void allowsKnownPrefixes() {
        store.save("trunkline.assistant.enabled", "true", "admin");
        store.save("trunkline.savings.routing.enabled", "true", "admin");
        store.save("quota.hot", "{}", "admin");
        store.save("response-cache.hot", "{}", "admin");
        verify(repository, org.mockito.Mockito.times(4)).save(any(RuntimeConfigEntity.class));
    }

    @Test
    @DisplayName("白名单拒绝敏感键：RUNTIME_CONFIG_KEY_FORBIDDEN 显式 400")
    void rejectsForbiddenKeyWith400() {
        ApiException ex = assertThrows(ApiException.class,
                () -> store.save("security.api-keys.some", "secret", "admin"));
        assertEquals("RUNTIME_CONFIG_KEY_FORBIDDEN", ex.getErrorCode());
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
    }

    @Test
    @DisplayName("持久化失败映射 RUNTIME_CONFIG_PERSIST_FAILED（默认 500）")
    void persistFailureMapsTo500() {
        when(repository.findById("quota.hot")).thenReturn(Optional.empty());
        doThrow(new RuntimeException("db down")).when(repository).save(any(RuntimeConfigEntity.class));
        ApiException ex = assertThrows(ApiException.class,
                () -> store.save("quota.hot", "{}", "admin"));
        assertEquals("RUNTIME_CONFIG_PERSIST_FAILED", ex.getErrorCode());
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatus());
    }

    @Test
    @DisplayName("loadAll 读库异常 fail-soft 返回空 map")
    void loadAllFailSoft() {
        when(repository.findAll()).thenThrow(new RuntimeException("db down"));
        assertTrue(store.loadAll().isEmpty());
    }

    @Test
    @DisplayName("get 命中返回配置值")
    void getReturnsValue() {
        RuntimeConfigEntity entity = RuntimeConfigEntity.builder()
                .configKey("quota.hot").configValue("{\"enabled\":true}")
                .updatedBy("admin").updatedAt(LocalDateTime.now()).build();
        when(repository.findById("quota.hot")).thenReturn(Optional.of(entity));
        assertEquals("{\"enabled\":true}", store.get("quota.hot").orElseThrow());
    }

    @Test
    @DisplayName("deleteByPrefix 委托仓库按前缀删除")
    void deleteByPrefixDelegates() {
        store.deleteByPrefix(RuntimeConfigStore.ASSISTANT_PREFIX);
        verify(repository).deleteByConfigKeyStartingWith(RuntimeConfigStore.ASSISTANT_PREFIX);
    }

    @Test
    @DisplayName("自定义 allow-prefixes 覆盖默认白名单")
    void customPrefixesOverrideDefault() {
        RuntimeConfigStore custom = new RuntimeConfigStore(repository, "custom.domains.");
        custom.save("custom.domains.foo", "bar", "admin");
        verify(repository).save(any(RuntimeConfigEntity.class));
        assertThrows(ApiException.class, () -> custom.save("quota.hot", "{}", "admin"));
    }
}
