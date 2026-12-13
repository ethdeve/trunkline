package org.unreal.modelrouter.router.cache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.router.model.ModelServiceRegistry.ServiceType;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1.5: 别名归一 / 租户命名空间 / 开关关闭逐字节一致的缓存键测试.
 */
@DisplayName("T1.5 响应缓存键增强测试")
class ResponseCacheKeyBuilderT15Test {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    @Test
    @DisplayName("别名归一: gpt-4o-2024-11-20 与 gpt-4o 同键")
    void aliasNormalizationMergesDatedSnapshots() {
        final ChatDTO.Request dated = chat("gpt-4o-2024-11-20", "hello");
        final ChatDTO.Request canonical = chat("gpt-4o", "hello");

        final String datedKey = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, dated, true, null);
        final String canonicalKey = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, canonical, true, null);

        assertEquals(datedKey, canonicalKey);
        assertTrue(datedKey.startsWith("rc:chat:gpt-4o:"), "可读段应归一为 gpt-4o");
    }

    @Test
    @DisplayName("开关关闭时带后缀模型键与原三参 build 逐字节一致")
    void disabledKeepsByteIdenticalKey() {
        final ChatDTO.Request dated = chat("gpt-4o-2024-11-20", "hello");
        final String threeArg = ResponseCacheKeyBuilder.build(TENANT_A, ServiceType.chat, dated);
        final String fourArgOff = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, dated, false, null);
        final String fourArgEmptyNs = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, dated, false, "");

        assertEquals(threeArg, fourArgOff);
        assertEquals(threeArg, fourArgEmptyNs);
        assertTrue(threeArg.contains("gpt-4o-2024-11-20"), "关闭时保留原模型段");
    }

    @Test
    @DisplayName("别名归一后与三参键不同（开启是有意变更）")
    void enabledChangesKey() {
        final ChatDTO.Request dated = chat("gpt-4o-2024-11-20", "hello");
        assertNotEquals(ResponseCacheKeyBuilder.build(TENANT_A, ServiceType.chat, dated),
                ResponseCacheKeyBuilder.build(TENANT_A, ServiceType.chat, dated, true, null));
    }

    @Test
    @DisplayName("归一化不误伤非日期后缀（gpt-4o-mini 保持原样）")
    void nonDateSuffixUntouched() {
        assertEquals("gpt-4o-mini", ResponseCacheKeyBuilder.normalizeModelAlias("gpt-4o-mini"));
        assertEquals("gpt-4o", ResponseCacheKeyBuilder.normalizeModelAlias("gpt-4o-2024-11-20"));
        assertEquals("claude-3", ResponseCacheKeyBuilder.normalizeModelAlias("claude-3-20241120"));
        assertEquals(null, ResponseCacheKeyBuilder.normalizeModelAlias(null));
    }

    @Test
    @DisplayName("跨租户相同 body 键不同（命名空间不改变隔离）")
    void crossTenantKeysDiffer() {
        final ChatDTO.Request request = chat("gpt-4", "same body");
        final String keyA = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, request, false, "ns1");
        final String keyB = ResponseCacheKeyBuilder.build(
                TENANT_B, ServiceType.chat, request, false, "ns1");

        assertNotEquals(keyA, keyB);
    }

    @Test
    @DisplayName("租户命名空间插入可读前缀段")
    void tenantNamespaceAddsPrefixSegment() {
        final ChatDTO.Request request = chat("gpt-4", "hello");
        final String withNs = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, request, false, "prod");

        assertTrue(withNs.startsWith("rc:prod:chat:gpt-4:"), withNs);
    }

    @Test
    @DisplayName("buildPrefix 带命名空间与归一，能命中归一后的键")
    void prefixMatchesNormalizedKey() {
        final String prefix = ResponseCacheKeyBuilder.buildPrefix(
                ServiceType.chat, "gpt-4o-2024-11-20", true, "prod");
        final String key = ResponseCacheKeyBuilder.build(
                TENANT_A, ServiceType.chat, chat("gpt-4o-2024-11-20", "hello"), true, "prod");

        assertEquals("rc:prod:chat:gpt-4o:", prefix);
        assertTrue(key.startsWith(prefix), "失效前缀必须能命中归一后的键");
    }

    @Test
    @DisplayName("三参 buildPrefix 与旧行为逐字节一致")
    void threeArgPrefixUnchanged() {
        assertEquals("rc:chat:gpt-4:", ResponseCacheKeyBuilder.buildPrefix(ServiceType.chat, "gpt-4"));
    }

    private static ChatDTO.Request chat(final String model, final String content) {
        return new ChatDTO.Request(model,
                List.of(new ChatDTO.Message("user", content, null)),
                false, null, 0.0d, null, null, null, null, null, "u1", null);
    }
}
