/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.config.core.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话粘性 DTO 的兼容规则（P4）。
 *
 * <p>本仓口径：服务端缺省「多实例时 tenant_model 开启」——未配置过不输出 sticky 键，
 * 写坏字段不写成 false（否则 getStickyScope 会把非 TRUE 当关闭，误关粘性）。</p>
 */
@DisplayName("P4 会话粘性配置 DTO 兼容规则")
class StickyConfigurationTest {

    @Test
    @DisplayName("defaultConfig 返回 null：未配置不输出 sticky 键（默认开启不动）")
    void defaultConfigMeansNotConfigured() {
        assertNull(StickyConfiguration.defaultConfig());
        assertFalse(ServiceConfiguration.defaultConfig().toMap().containsKey("sticky"),
                "默认配置 GET 回读不得携带 sticky 键");
    }

    @Test
    @DisplayName("fromMap 接受布尔与 true/false 字符串")
    void fromMapAcceptsBooleanAndString() {
        assertEquals(Boolean.TRUE, StickyConfiguration.fromMap(Map.of("enabled", true)).enabled());
        assertEquals(Boolean.FALSE, StickyConfiguration.fromMap(Map.of("enabled", "false")).enabled());
        assertEquals(Boolean.TRUE, StickyConfiguration.fromMap(Map.of("enabled", " TRUE ")).enabled());
    }

    @Test
    @DisplayName("fromMap 对无法识别的值返回 null，绝不误写成 false（防误关粘性）")
    void fromMapNeverCoercesGarbageToFalse() {
        StickyConfiguration bad = StickyConfiguration.fromMap(Map.of("enabled", "yes-please"));
        assertNull(bad.enabled(), "写坏字段不得解析成 false");
        assertFalse(bad.toMap().containsKey("enabled"), "toMap 不得把 null 写成 enabled:null");
    }

    @Test
    @DisplayName("fromMap(null/空 Map) 返回 null；toMap 只输出非 null 字段")
    void nullAndEmptyMapAndToMap() {
        assertNull(StickyConfiguration.fromMap(null));
        assertNull(StickyConfiguration.fromMap(new HashMap<>()));
        Map<String, Object> map = new StickyConfiguration(false, "tenant_model").toMap();
        assertEquals(2, map.size());
        assertEquals(false, map.get("enabled"));
        assertEquals("tenant_model", map.get("affinityKeyScope"));
    }

    @Test
    @DisplayName("ServiceConfiguration round-trip：sticky 显式关闭经 fromMap/toMap 保留")
    void roundTripPreservesExplicitDisable() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("adapter", "openai");
        raw.put("sticky", Map.of("enabled", false, "affinityKeyScope", "tenant_model"));
        ServiceConfiguration config = ServiceConfiguration.fromMap(raw);

        assertTrue(config.sticky() != null);
        assertEquals(false, config.sticky().enabled());
        assertEquals(false, ((Map<?, ?>) config.toMap().get("sticky")).get("enabled"));
    }
}
