/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.config.core.OssPricingProperties;
import org.unreal.modelrouter.persistence.store.OssModelPriceStore;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OSS 基础价启动导入单测：配置导入 / 单条失败跳过 / 幂等覆盖 / 空配置零开销。
 *
 * @author Trunkline Team
 */
class OssModelPricingImporterTest {

    private OssModelPriceStore store;
    private OssPricingProperties properties;
    private OssModelPricingImporter importer;

    @BeforeEach
    void setUp() {
        store = mock(OssModelPriceStore.class);
        properties = new OssPricingProperties();
        importer = new OssModelPricingImporter(store, properties);
    }

    private static OssPricingProperties.ModelPrice model(final String name) {
        final OssPricingProperties.ModelPrice m = new OssPricingProperties.ModelPrice();
        m.setModelName(name);
        m.setInputPerUnit(new BigDecimal("0.1"));
        m.setOutputPerUnit(new BigDecimal("0.2"));
        m.setCachePerUnit(new BigDecimal("0.05"));
        return m;
    }

    @Test
    @DisplayName("空配置零开销：不写库")
    void emptyConfigNoop() {
        assertEquals(0, importer.importPrices());
        verify(store, times(0)).upsert(any(OssModelPriceStore.Upsert.class));
    }

    @Test
    @DisplayName("按配置导入三价（¥/千 token），成功条数正确并清缓存")
    void importsPrices() {
        properties.setModels(List.of(model("m1"), model("m2")));
        assertEquals(2, importer.importPrices());
        verify(store, times(2)).upsert(any(OssModelPriceStore.Upsert.class));
        verify(store, times(1)).invalidateAll();
    }

    @Test
    @DisplayName("单条失败只跳过，不阻断其他条目")
    void singleFailureSkipped() {
        properties.setModels(List.of(model("bad"), model("ok")));
        when(store.upsert(any(OssModelPriceStore.Upsert.class))).thenAnswer(invocation -> {
            final OssModelPriceStore.Upsert u = invocation.getArgument(0);
            if ("bad".equals(u.modelName())) {
                throw new RuntimeException("db down");
            }
            return null;
        });
        assertEquals(1, importer.importPrices());
        verify(store, times(2)).upsert(any(OssModelPriceStore.Upsert.class));
    }

    @Test
    @DisplayName("空 modelName 跳过；重复导入走 upsert 幂等（主键覆盖）")
    void skipsBlankAndIdempotent() {
        final OssPricingProperties.ModelPrice blank = model("  ");
        properties.setModels(List.of(blank, model("m1"), model("m1")));
        assertEquals(2, importer.importPrices());
        verify(store, times(2)).upsert(any(OssModelPriceStore.Upsert.class));
    }
}
