package org.unreal.modelrouter.config.cluster;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.config.SecurityConfigurationManager;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;
import org.unreal.modelrouter.config.core.ServiceInstanceManager;
import org.unreal.modelrouter.persistence.store.ConfigKeys;
import org.unreal.modelrouter.persistence.store.ConfigVersionAllocator;
import org.unreal.modelrouter.persistence.store.StoreManager;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import org.unreal.modelrouter.router.pool.PoolSelector;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 配置同步服务的行为测试（上游 #1132 移植 + P19 六线扩展）。
 *
 * <p>关注边界：基线确立后立即刷新一次（冷启动收敛，Trunkline 扩展语义——多副本联测
 * 实测教训：启动间隙另一副本写入的配置，若基线只记不刷，本地过期视图会粘到下一次写入）、
 * 版本前进才再次刷新、读版本失败不误判、关闭开关 tick 不同步。
 * 六条版本线（主配置/API Key/池/熔断/限速/安全配置）均有覆盖。</p>
 */
@DisplayName("跨副本配置同步（P19）")
class ClusterConfigSyncServiceTest {

    private StoreManager storeManager;
    private ModelServiceRegistry modelServiceRegistry;
    private ApiKeyService apiKeyService;
    private PoolSelector poolSelector;
    private ServiceInstanceManager instanceManager;
    private SecurityConfigurationManager securityManager;
    private ObjectProvider<SecurityConfigurationManager> securityProvider;
    private ClusterConfigSyncProperties properties;
    private ClusterConfigSyncService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        storeManager = Mockito.mock(StoreManager.class);
        modelServiceRegistry = Mockito.mock(ModelServiceRegistry.class);
        apiKeyService = Mockito.mock(ApiKeyService.class);
        poolSelector = Mockito.mock(PoolSelector.class);
        instanceManager = Mockito.mock(ServiceInstanceManager.class);
        securityManager = Mockito.mock(SecurityConfigurationManager.class);
        properties = new ClusterConfigSyncProperties();

        ObjectProvider<ConfigVersionAllocator> allocatorProvider = Mockito.mock(ObjectProvider.class);
        when(allocatorProvider.getIfAvailable()).thenReturn(null); // 走快照 fallback
        ObjectProvider<ModelServiceRegistry> registryProvider = Mockito.mock(ObjectProvider.class);
        when(registryProvider.getIfAvailable()).thenReturn(modelServiceRegistry);
        ObjectProvider<ApiKeyService> apiKeyProvider = Mockito.mock(ObjectProvider.class);
        when(apiKeyProvider.getIfAvailable()).thenReturn(apiKeyService);
        ObjectProvider<PoolSelector> poolProvider = Mockito.mock(ObjectProvider.class);
        when(poolProvider.getIfAvailable()).thenReturn(poolSelector);
        ObjectProvider<ServiceInstanceManager> instanceProvider = Mockito.mock(ObjectProvider.class);
        when(instanceProvider.getIfAvailable()).thenReturn(instanceManager);
        ObjectProvider<SecurityConfigurationManager> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(securityManager);
        securityProvider = provider;

        service = new ClusterConfigSyncService(
                storeManager, allocatorProvider, registryProvider, apiKeyProvider,
                poolProvider, instanceProvider, securityProvider,
                Mockito.mock(ClusterEventBus.class), properties);
        when(storeManager.getConfigVersions(ConfigKeys.CURRENT_CONFIG_KEY)).thenReturn(List.of(3));
        when(storeManager.getConfigVersions(ClusterConfigSyncService.API_KEY_STORE_KEY)).thenReturn(List.of(1));
        when(storeManager.getConfigVersions("pool_definitions")).thenReturn(List.of(2));
        when(storeManager.getConfigVersions("instance_circuit_breaker")).thenReturn(List.of(1));
        when(storeManager.getConfigVersions("instance_rate_limit")).thenReturn(List.of(1));
        when(storeManager.getConfigVersions(ClusterConfigSyncService.SECURITY_CONFIG_STORE_KEY))
                .thenReturn(List.of(1));
    }

    @Test
    @DisplayName("首轮同步建立基线并各刷新一次（冷启动收敛）")
    void firstSyncEstablishesBaselineAndRefreshesOnce() {
        service.forceSyncNow();

        verify(modelServiceRegistry, times(1)).refreshFromMergedConfig();
        verify(apiKeyService, times(1)).refreshCacheFromSharedStore();
        verify(poolSelector, times(1)).invalidateAllTenants();
        verify(instanceManager, times(1)).loadCircuitBreakerConfigsIntoManager();
        verify(instanceManager, times(1)).loadRateLimitConfigsIntoManager();
        verify(securityManager, times(1)).reloadRuntimeFromSharedStore();
        assertEquals(3, service.getAppliedConfigVersion());
        assertEquals(1, service.getAppliedApiKeyVersion());
        assertEquals(1, service.getAppliedSecurityConfigVersion());
    }

    @Test
    @DisplayName("主配置/API Key 版本前进触发再次刷新")
    void newerVersionTriggersRefresh() {
        service.forceSyncNow();
        when(storeManager.getConfigVersions(ConfigKeys.CURRENT_CONFIG_KEY)).thenReturn(List.of(4));
        when(storeManager.getConfigVersions(ClusterConfigSyncService.API_KEY_STORE_KEY)).thenReturn(List.of(2));

        service.forceSyncNow();

        verify(modelServiceRegistry, times(2)).refreshFromMergedConfig();
        verify(apiKeyService, times(2)).refreshCacheFromSharedStore();
        assertEquals(4, service.getAppliedConfigVersion());
        assertEquals(2, service.getAppliedApiKeyVersion());
    }

    @Test
    @DisplayName("池版本前进触发全部租户桶失效")
    void newerPoolVersionInvalidatesAllTenants() {
        service.forceSyncNow();
        when(storeManager.getConfigVersions("pool_definitions")).thenReturn(List.of(3));

        service.forceSyncNow();

        verify(poolSelector, times(2)).invalidateAllTenants();
    }

    @Test
    @DisplayName("熔断/限速版本前进触发运行时重载")
    void newerCircuitAndRateVersionsReloadRuntime() {
        service.forceSyncNow();
        when(storeManager.getConfigVersions("instance_circuit_breaker")).thenReturn(List.of(2));
        when(storeManager.getConfigVersions("instance_rate_limit")).thenReturn(List.of(2));

        service.forceSyncNow();

        verify(instanceManager, times(2)).loadCircuitBreakerConfigsIntoManager();
        verify(instanceManager, times(2)).loadRateLimitConfigsIntoManager();
    }

    @Test
    @DisplayName("安全配置版本前进触发运行时重载，未变不重复刷新")
    void newerSecurityConfigVersionReloadsRuntime() {
        service.forceSyncNow();
        when(storeManager.getConfigVersions(ClusterConfigSyncService.SECURITY_CONFIG_STORE_KEY))
                .thenReturn(List.of(2));

        service.forceSyncNow();
        verify(securityManager, times(2)).reloadRuntimeFromSharedStore();
        assertEquals(2, service.getAppliedSecurityConfigVersion());

        service.forceSyncNow();
        verify(securityManager, Mockito.times(2)).reloadRuntimeFromSharedStore();
    }

    @Test
    @DisplayName("安全配置管理器未就绪时跳过刷新且不推进基线，就绪后下周期补齐")
    void securityManagerNotReadyKeepsAppliedVersion() {
        service.forceSyncNow();
        when(storeManager.getConfigVersions(ClusterConfigSyncService.SECURITY_CONFIG_STORE_KEY))
                .thenReturn(List.of(2));

        // 管理器未就绪：刷新跳过，基线不推进
        when(securityProvider.getIfAvailable()).thenReturn(null);
        service.forceSyncNow();
        verify(securityManager, times(1)).reloadRuntimeFromSharedStore();
        assertEquals(1, service.getAppliedSecurityConfigVersion());

        // 恢复就绪：下一周期补齐刷新
        when(securityProvider.getIfAvailable()).thenReturn(securityManager);
        service.forceSyncNow();
        verify(securityManager, times(2)).reloadRuntimeFromSharedStore();
        assertEquals(2, service.getAppliedSecurityConfigVersion());
    }

    @Test
    @DisplayName("版本未变时不重复刷新")
    void unchangedVersionDoesNotRefresh() {
        service.forceSyncNow();
        service.forceSyncNow();

        verify(modelServiceRegistry, times(1)).refreshFromMergedConfig();
        verify(poolSelector, times(1)).invalidateAllTenants();
        verify(apiKeyService, times(1)).refreshCacheFromSharedStore();
    }

    @Test
    @DisplayName("读取版本失败时跳过该周期，不得把已应用版本写成 -1")
    void readFailureKeepsAppliedVersion() {
        service.forceSyncNow();
        when(storeManager.getConfigVersions(anyString())).thenThrow(new IllegalStateException("db down"));

        service.forceSyncNow();

        verify(modelServiceRegistry, times(1)).refreshFromMergedConfig();
        assertEquals(3, service.getAppliedConfigVersion());
        assertEquals(1, service.getAppliedApiKeyVersion());
    }

    @Test
    @DisplayName("关闭开关后定时 tick 不做任何同步")
    void disabledSyncDoesNothing() {
        service.forceSyncNow();
        assertEquals(3, service.getAppliedConfigVersion());

        service.resetBaseline();
        properties.setEnabled(false);
        service.tick();

        assertEquals(-1, service.getAppliedConfigVersion());
        assertEquals(-1, service.getAppliedApiKeyVersion());
    }
}
