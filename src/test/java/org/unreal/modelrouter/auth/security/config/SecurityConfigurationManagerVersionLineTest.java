package org.unreal.modelrouter.auth.security.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.unreal.modelrouter.auth.security.config.properties.SecurityProperties;
import org.unreal.modelrouter.config.cluster.ConfigChangePublisher;
import org.unreal.modelrouter.persistence.store.ConfigVersionAllocator;
import org.unreal.modelrouter.persistence.store.StoreManager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SecurityConfigurationManager 安全配置版本线单元测试（P19 Trunkline 扩展）。
 *
 * <p>覆盖：计数器分配 + 快照/v0 双写 + 广播的主路径；测试桩缺分配器时的
 * 快照 max+1 回退路径；事务模板回调的透传。</p>
 */
@DisplayName("安全配置版本线（P19）")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SecurityConfigurationManagerVersionLineTest {

    private static final String SECURITY_CONFIG_KEY = "security-config";

    @Mock
    private SecurityProperties securityProperties;

    @Mock
    private StoreManager storeManager;

    @Mock
    private SecurityConfigMergeService configMergeService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private SecurityConfigurationValidator validator;

    @Mock
    private ConfigVersionAllocator versionAllocator;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private ConfigChangePublisher changePublisher;

    private SecurityConfigurationManager manager;

    @BeforeEach
    void setUp() {
        manager = new SecurityConfigurationManager(
                securityProperties, storeManager, configMergeService, eventPublisher, validator);
    }

    private void inject(final Object value, final String field) {
        org.springframework.test.util.ReflectionTestUtils.setField(manager, field, value);
    }

    @Test
    @DisplayName("主路径：计数器分配版本 + 快照/v0 双写 + 广播")
    void savesNewVersionViaAllocatorAndBroadcasts() {
        inject(versionAllocator, "versionAllocator");
        inject(transactionTemplate, "transactionTemplate");
        inject(changePublisher, "changePublisher");
        when(versionAllocator.allocate(SECURITY_CONFIG_KEY)).thenReturn(7);
        // 模拟事务模板透传回调
        when(transactionTemplate.execute(any())).thenAnswer(inv ->
                ((TransactionCallback<?>) inv.getArgument(0))
                        .doInTransaction(new SimpleTransactionStatus()));

        final Map<String, Object> config = new HashMap<>();
        config.put("jwt", new HashMap<>());

        final int version = manager.saveSecurityAsNewVersion(config);

        assertEquals(7, version);
        verify(storeManager).saveConfigVersion(SECURITY_CONFIG_KEY, config, 7);
        verify(storeManager).saveConfig(eq(SECURITY_CONFIG_KEY), any());
        verify(changePublisher).publishConfigChanged("security-config");
    }

    @Test
    @DisplayName("回退路径：未注入分配器/事务模板时用快照 max+1，且不广播")
    void fallsBackToSnapshotMaxPlusOneWithoutAllocator() {
        when(storeManager.getConfigVersions(SECURITY_CONFIG_KEY)).thenReturn(List.of(1, 3));

        final Map<String, Object> config = new HashMap<>();
        config.put("jwt", new HashMap<>());

        final int version = manager.saveSecurityAsNewVersion(config);

        assertEquals(4, version);
        verify(storeManager).saveConfigVersion(SECURITY_CONFIG_KEY, config, 4);
        verify(changePublisher, never()).publishConfigChanged(anyString());
    }

    @Test
    @DisplayName("同步刷新入口：合并共享库配置后刷新运行时并发事件")
    void reloadRuntimeFromSharedStoreMergesAndPublishes() {
        final Map<String, Object> merged = new HashMap<>();
        merged.put("jwt", new HashMap<>());
        when(configMergeService.getMergedSecurityConfig()).thenReturn(merged);

        manager.reloadRuntimeFromSharedStore();

        verify(configMergeService).getMergedSecurityConfig();
        verify(eventPublisher).publishEvent(any(SecurityConfigurationChangeEvent.class));
    }

    @Test
    @DisplayName("Mono reloadConfiguration 与同步入口行为一致")
    void reactiveReloadDelegatesToRuntimeReload() {
        final Map<String, Object> merged = new HashMap<>();
        merged.put("jwt", new HashMap<>());
        lenient().when(configMergeService.getMergedSecurityConfig()).thenReturn(merged);

        reactor.test.StepVerifier.create(manager.reloadConfiguration())
                .verifyComplete();

        verify(configMergeService).getMergedSecurityConfig();
        verify(eventPublisher).publishEvent(any(SecurityConfigurationChangeEvent.class));
    }

    @Test
    @DisplayName("persistSanitizationRuntime：运行时脱敏配置落库为 security-config 新版本")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void persistsRuntimeSanitizationAsNewVersion() {
        final SecurityProperties realProps = new SecurityProperties();
        realProps.getSanitization().getRequest().setEnabled(false);
        realProps.getSanitization().getRequest().setPiiPatterns(List.of("1[3-9]\\d{9}"));
        manager = new SecurityConfigurationManager(
                realProps, storeManager, configMergeService, eventPublisher, validator);

        when(configMergeService.getPersistedSecurityConfig()).thenReturn(new HashMap<>());
        lenient().when(configMergeService.getDefaultSecurityConfig()).thenReturn(new HashMap<>());
        when(storeManager.getConfigVersions(SECURITY_CONFIG_KEY)).thenReturn(List.of(1, 2));

        manager.persistSanitizationRuntime();

        final org.mockito.ArgumentCaptor<Map<String, Object>> captor =
                org.mockito.ArgumentCaptor.forClass((Class) Map.class);
        verify(storeManager).saveConfigVersion(eq(SECURITY_CONFIG_KEY), captor.capture(), eq(3));
        final Map<String, Object> persisted = captor.getValue();
        assertTrue(persisted.containsKey("sanitization"));
        final Map<String, Object> sanitization = (Map<String, Object>) persisted.get("sanitization");
        final Map<String, Object> request = (Map<String, Object>) sanitization.get("request");
        assertEquals(Boolean.FALSE, request.get("enabled"));
        assertEquals(List.of("1[3-9]\\d{9}"), request.get("piiPatterns"));
    }

    @Test
    @DisplayName("同步刷新侧：sanitization 快照应用回运行时 SecurityProperties")
    void reloadRuntimeAppliesSanitizationSnapshot() {
        final SecurityProperties realProps = new SecurityProperties();
        manager = new SecurityConfigurationManager(
                realProps, storeManager, configMergeService, eventPublisher, validator);

        final Map<String, Object> merged = new HashMap<>();
        final Map<String, Object> sanitization = new HashMap<>();
        sanitization.put("request", Map.of("enabled", false, "piiPatterns", List.of("1[3-9]\\d{9}")));
        sanitization.put("response", Map.of("enabled", true));
        merged.put("sanitization", sanitization);
        when(configMergeService.getMergedSecurityConfig()).thenReturn(merged);

        manager.reloadRuntimeFromSharedStore();

        assertFalse(realProps.getSanitization().getRequest().isEnabled());
        assertEquals(List.of("1[3-9]\\d{9}"), realProps.getSanitization().getRequest().getPiiPatterns());
        assertTrue(realProps.getSanitization().getResponse().isEnabled());
        verify(eventPublisher).publishEvent(any(SecurityConfigurationChangeEvent.class));
    }
}
