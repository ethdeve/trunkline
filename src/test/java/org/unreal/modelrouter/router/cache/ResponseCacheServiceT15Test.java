package org.unreal.modelrouter.router.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.ResponseCacheProperties;
import org.unreal.modelrouter.monitor.monitoring.collector.MetricsCollector;
import org.unreal.modelrouter.router.model.ModelServiceRegistry.ServiceType;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/**
 * T1.5: ResponseCacheService 的 ttlSeconds 覆盖 / 热改同步 / 命名空间失效测试.
 */
@DisplayName("T1.5 响应缓存服务增强测试")
@ExtendWith(MockitoExtension.class)
class ResponseCacheServiceT15Test {

    @Mock
    private CacheStore cacheStore;

    @Mock
    private MetricsCollector metricsCollector;

    private ResponseCacheProperties properties;
    private ResponseCacheService service;

    @BeforeEach
    void setUp() {
        properties = new ResponseCacheProperties();
        properties.setEnabled(true);
        properties.setTtl(Duration.ofMinutes(5));
        service = new ResponseCacheService(cacheStore, properties, metricsCollector);
    }

    @Test
    @DisplayName("ttlSeconds 为 null 时沿用 ttl（不造双口径）")
    void nullTtlSecondsFallsBack() {
        service.store("rc:chat:gpt-4:x", "data");
        verify(cacheStore).put("rc:chat:gpt-4:x", "data", Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("ttlSeconds 非 null 时覆盖 ttl")
    void ttlSecondsOverrides() {
        properties.setTtlSeconds(30L);
        service.store("rc:chat:gpt-4:x", "data");
        verify(cacheStore).put("rc:chat:gpt-4:x", "data", Duration.ofSeconds(30));
    }

    @Test
    @DisplayName("updateRuntimeConfig 热改 ttlSeconds 与 ttl 同步（store 与 snapshot 同值）")
    void runtimeUpdateSyncsBothFields() {
        final Map<String, Object> snap = service.updateRuntimeConfig(null, null, null, 60L);

        assertEquals(60L, snap.get("ttlSeconds"));
        assertEquals(Duration.ofSeconds(60), properties.getTtl());
        assertEquals(60L, properties.getTtlSeconds());
        service.store("rc:chat:gpt-4:x", "data");
        verify(cacheStore).put("rc:chat:gpt-4:x", "data", Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("buildKey 透传别名归一与命名空间配置")
    void buildKeyUsesConfiguredOptions() {
        properties.setAliasNormalizationEnabled(true);
        properties.setTenantNamespace("prod");
        final ChatDTO.Request dated = new ChatDTO.Request("gpt-4o-2024-11-20",
                List.of(new ChatDTO.Message("user", "hello", null)),
                false, null, 0.0d, null, null, null, null, null, "u1", null);

        final String key = service.buildKey("tenant-a", ServiceType.chat, dated);

        assertTrue(key.startsWith("rc:prod:chat:gpt-4o:"), key);
    }

    @Test
    @DisplayName("invalidate 按命名空间+归一前缀删除")
    void invalidateUsesNamespacePrefix() {
        properties.setAliasNormalizationEnabled(true);
        properties.setTenantNamespace("prod");

        service.invalidate(ServiceType.chat, "gpt-4o-2024-11-20");

        verify(cacheStore).deleteByPrefix("rc:prod:chat:gpt-4o:");
    }

    @Test
    @DisplayName("snapshot 暴露新配置项")
    void snapshotExposesNewOptions() {
        properties.setAliasNormalizationEnabled(true);
        properties.setTenantNamespace("prod");
        properties.setTtlSeconds(45L);

        final Map<String, Object> snap = service.snapshot();

        assertEquals(true, snap.get("aliasNormalizationEnabled"));
        assertEquals("prod", snap.get("tenantNamespace"));
        assertEquals(45L, snap.get("ttlSeconds"));
    }
}
