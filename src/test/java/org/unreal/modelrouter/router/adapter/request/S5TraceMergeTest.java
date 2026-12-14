/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.adapter.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * B3：S5 拒写 trace 合入 metadata 的单测（唯一实现 {@link TokenUsageExtractor#mergeS5Trace}）.
 */
@DisplayName("B3 S5 trace metadata 合并")
class S5TraceMergeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("无 reason → 原样返回 metadata（null/null）")
    void noReason() {
        assertEquals("{\"a\":1}", TokenUsageExtractor.mergeS5Trace("{\"a\":1}", null));
        assertEquals("{\"a\":1}", TokenUsageExtractor.mergeS5Trace("{\"a\":1}", "  "));
        assertNull(TokenUsageExtractor.mergeS5Trace(null, null));
    }

    @Test
    @DisplayName("无 metadata + 有 reason → 生成合法 JSON 对象")
    void noMetadata() throws Exception {
        final String merged = TokenUsageExtractor.mergeS5Trace(null, "S5_CAPABILITY_FLOOR");
        final JsonNode node = MAPPER.readTree(merged);
        assertTrue(node.isObject());
        assertTrue(node.get("s5CapabilityFloor").asBoolean());
        assertEquals("S5_CAPABILITY_FLOOR", node.get("s5Reason").asText());
    }

    @Test
    @DisplayName("对象 metadata → 叠加两键且保留原字段")
    void objectMetadata() throws Exception {
        final String merged = TokenUsageExtractor.mergeS5Trace("{\"estimated\":true}", "S5_X");
        final JsonNode node = MAPPER.readTree(merged);
        assertTrue(node.get("estimated").asBoolean());
        assertTrue(node.get("s5CapabilityFloor").asBoolean());
        assertEquals("S5_X", node.get("s5Reason").asText());
    }

    @Test
    @DisplayName("B3 核心：数组/字符串/非法 JSON metadata → 原样返回，绝不拼非法串")
    void nonObjectMetadataReturnsAsIs() {
        for (final String bad : new String[]{"[1,2]", "\"text\"", "123", "not-json{", "{broken"}) {
            final String result = TokenUsageExtractor.mergeS5Trace(bad, "S5_X");
            assertEquals(bad, result, "非对象 metadata 应原样返回: " + bad);
            if (!"not-json{".equals(bad) && !"{broken".equals(bad)) {
                // 合法 JSON 但没有 trace 键（不被污染）
                try {
                    assertFalse(MAPPER.readTree(result).has("s5Reason"));
                } catch (final Exception e) {
                    throw new AssertionError(e);
                }
            }
        }
    }

    @Test
    @DisplayName("reason 含引号/反斜杠 → Jackson 正确转义，输出仍是合法 JSON")
    void reasonEscaped() throws Exception {
        final String reason = "S5 \"quoted\" \\ path";
        final String merged = TokenUsageExtractor.mergeS5Trace("{}", reason);
        final JsonNode node = MAPPER.readTree(merged);
        assertEquals(reason, node.get("s5Reason").asText());
    }
}
