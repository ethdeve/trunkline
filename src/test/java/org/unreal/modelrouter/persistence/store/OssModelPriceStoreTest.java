/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.persistence.jpa.entity.OssModelPriceEntity;
import org.unreal.modelrouter.persistence.jpa.repository.OssModelPriceRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OSS 基础价表 Store 单测（V21）：缓存、fail-soft、upsert 时间戳与门禁。
 *
 * @author Trunkline Team
 */
class OssModelPriceStoreTest {

    private OssModelPriceRepository repository;
    private OssModelPriceStore store;

    @BeforeEach
    void setUp() {
        repository = mock(OssModelPriceRepository.class);
        store = new OssModelPriceStore(repository);
    }

    private static OssModelPriceEntity row(final String model) {
        return OssModelPriceEntity.builder()
                .modelName(model)
                .priceInput(new BigDecimal("0.100000"))
                .priceOutput(new BigDecimal("0.200000"))
                .priceCache(new BigDecimal("0.050000"))
                .currency("CNY")
                .enabled(true)
                .build();
    }

    @Test
    @DisplayName("find 命中缓存：两次查询只查库一次")
    void findCachesHit() {
        when(repository.findById("m1")).thenReturn(Optional.of(row("m1")));
        assertEquals("m1", store.find("m1").orElseThrow().modelName());
        assertEquals("m1", store.find("m1").orElseThrow().modelName());
        verify(repository, times(1)).findById("m1");
    }

    @Test
    @DisplayName("find 未命中负缓存：空行不反复查库")
    void findCachesMiss() {
        when(repository.findById("missing")).thenReturn(Optional.empty());
        assertTrue(store.find("missing").isEmpty());
        assertTrue(store.find("missing").isEmpty());
        verify(repository, times(1)).findById("missing");
    }

    @Test
    @DisplayName("find 读异常 fail-soft 返回 empty 且不缓存")
    void findFailSoft() {
        when(repository.findById("bad")).thenThrow(new RuntimeException("db down"));
        assertTrue(store.find("bad").isEmpty());
        assertTrue(store.find("bad").isEmpty());
        verify(repository, times(2)).findById("bad");
    }

    @Test
    @DisplayName("hasAnyPrice 三态：有价 true / 无价 false / 异常 false")
    void hasAnyPriceStates() {
        when(repository.existsByEnabledTrueAndPriceInputNotNullAndPriceOutputNotNull()).thenReturn(true);
        assertTrue(store.hasAnyPrice());
        when(repository.existsByEnabledTrueAndPriceInputNotNullAndPriceOutputNotNull()).thenReturn(false);
        assertFalse(store.hasAnyPrice());
        when(repository.existsByEnabledTrueAndPriceInputNotNullAndPriceOutputNotNull())
                .thenThrow(new RuntimeException("db down"));
        assertFalse(store.hasAnyPrice());
    }

    @Test
    @DisplayName("findAll 异常返回空列表，不阻断调用方")
    void findAllFailSoft() {
        when(repository.findAll()).thenThrow(new RuntimeException("db down"));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    @DisplayName("upsert 新建行：三价落列、时间戳手动填充、默认值生效、缓存失效")
    void upsertNewRow() {
        when(repository.findById("new")).thenReturn(Optional.empty());
        when(repository.save(any(OssModelPriceEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        final OssModelPriceStore.PriceRow saved = store.upsert(new OssModelPriceStore.Upsert(
                "new", "openai", new BigDecimal("0.100000"), new BigDecimal("0.200000"),
                new BigDecimal("0.050000"), null, null, "备注"));

        assertEquals("new", saved.modelName());
        assertEquals(new BigDecimal("0.050000"), saved.priceCache());
        assertEquals("CNY", saved.currency());
        assertTrue(saved.enabled());
        assertTrue(saved.fullyPriced());

        final org.mockito.ArgumentCaptor<OssModelPriceEntity> captor =
                org.mockito.ArgumentCaptor.forClass(OssModelPriceEntity.class);
        verify(repository).save(captor.capture());
        final OssModelPriceEntity entity = captor.getValue();
        assertNotNull(entity.getCreatedAt());
        assertNotNull(entity.getUpdatedAt());
        assertTrue(entity.getCreatedAt().isBefore(LocalDateTime.now().plusSeconds(1)));
    }

    @Test
    @DisplayName("upsert 覆盖旧行：created_at 保留、updated_at 刷新")
    void upsertExistingRow() {
        final OssModelPriceEntity existing = row("old");
        existing.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(repository.findById("old")).thenReturn(Optional.of(existing));
        when(repository.save(any(OssModelPriceEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        store.upsert(new OssModelPriceStore.Upsert("old", null, new BigDecimal("0.3"),
                new BigDecimal("0.4"), null, "CNY", true, null));

        assertEquals(LocalDateTime.of(2026, 1, 1, 0, 0), existing.getCreatedAt());
        assertNotNull(existing.getUpdatedAt());
    }
}
