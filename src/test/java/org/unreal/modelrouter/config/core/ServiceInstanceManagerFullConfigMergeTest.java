/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.config.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.unreal.modelrouter.common.dto.ServiceInstanceDTO;
import org.unreal.modelrouter.config.dto.CreateServiceInstanceRequest;
import org.unreal.modelrouter.persistence.jpa.entity.ServiceConfigEntity;
import org.unreal.modelrouter.persistence.jpa.entity.ServiceInstanceEntity;
import org.unreal.modelrouter.persistence.jpa.repository.InstanceCircuitBreakerRepository;
import org.unreal.modelrouter.persistence.jpa.repository.InstanceRateLimitRepository;
import org.unreal.modelrouter.persistence.jpa.repository.ServiceConfigRepository;
import org.unreal.modelrouter.persistence.jpa.repository.ServiceInstanceRepository;
import org.unreal.modelrouter.router.circuitbreaker.CircuitBreakerManager;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import org.unreal.modelrouter.router.pool.PoolPersistenceService;
import org.unreal.modelrouter.router.ratelimit.RateLimitManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 实例变更不得清空服务级子配置（上游 #1102 对齐）。
 *
 * <p>{@code buildFullConfigFromDatabase} 修复前用实体表重建整段 services——
 * {@code ServiceConfigEntity} 只有 adapter/loadBalanceType 两列，服务级
 * rateLimit/circuitBreaker/fallback 与自定义键只存在于 config_data，
 * 会在下一次实例增删时被静默清空。修复后以持久化基线为底做合并，
 * 实体只覆盖 DB 权威字段（adapter / loadBalance.type / 实例成员）。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("实例变更保留服务级子配置（#1102 对齐）")
class ServiceInstanceManagerFullConfigMergeTest {

    private static final Long CHAT_CONFIG_ID = 1L;
    private static final String RUNTIME_ID = "uuid-runtime-001";

    @Mock
    private ServiceInstanceRepository serviceInstanceRepository;
    @Mock
    private InstanceRateLimitRepository rateLimitRepository;
    @Mock
    private InstanceCircuitBreakerRepository circuitBreakerRepository;
    @Mock
    private ServiceConfigRepository serviceConfigRepository;
    @Mock
    private ConfigurationService configurationService;
    @Mock
    private org.unreal.modelrouter.config.core.manager.ConfigVersionManager configVersionManager;
    @Mock
    private ModelServiceRegistry modelServiceRegistry;
    @Mock
    private CircuitBreakerManager circuitBreakerManager;
    @Mock
    private org.unreal.modelrouter.persistence.jpa.repository.ModelProviderRepository modelProviderRepository;
    @Mock
    private org.unreal.modelrouter.router.checker.ServiceStateManager serviceStateManager;
    @Mock
    private RateLimitManager rateLimitManager;
    @Mock
    private PoolPersistenceService poolPersistenceService;
    @Mock
    private org.unreal.modelrouter.config.dependency.DependencyCheckService dependencyCheckService;

    @Captor
    private ArgumentCaptor<Map<String, Object>> configCaptor;

    private ServiceInstanceManager manager;

    @BeforeEach
    void setUp() {
        manager = new ServiceInstanceManager(
                serviceInstanceRepository, rateLimitRepository, circuitBreakerRepository,
                serviceConfigRepository, configurationService, configVersionManager,
                modelServiceRegistry, circuitBreakerManager, modelProviderRepository,
                serviceStateManager, rateLimitManager, poolPersistenceService, dependencyCheckService);

        when(serviceInstanceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(serviceConfigRepository.findFirstByServiceTypeAndIsLatestTrue("chat"))
                .thenReturn(Optional.of(chatConfig()));
        when(serviceConfigRepository.findById(CHAT_CONFIG_ID)).thenReturn(Optional.of(chatConfig()));
        when(serviceConfigRepository.findAllByIsLatestTrue()).thenReturn(List.of(chatConfig()));
        when(serviceInstanceRepository.findByServiceConfigId(CHAT_CONFIG_ID))
                .thenReturn(List.of(chatInstance()));
        when(rateLimitRepository.findByInstanceId(anyLong())).thenReturn(Optional.empty());
        when(circuitBreakerRepository.findByInstanceId(anyLong())).thenReturn(Optional.empty());
    }

    private ServiceConfigEntity chatConfig() {
        return ServiceConfigEntity.builder()
                .id(CHAT_CONFIG_ID)
                .configKey("chat")
                .serviceType("chat")
                .adapter("openai-compat")
                .loadBalanceType("round-robin")
                .build();
    }

    private ServiceInstanceEntity chatInstance() {
        return ServiceInstanceEntity.builder()
                .id(100L)
                .serviceConfigId(CHAT_CONFIG_ID)
                .instanceName("glm-5.1")
                .instanceId(RUNTIME_ID)
                .baseUrl("https://yq.sh-cloudwalk.com")
                .path("/v1/chat/completions")
                .weight(2)
                .status("ACTIVE")
                .build();
    }

    /** 持久化基线：services.chat 带服务级 rateLimit/fallback、自定义键与实例级 fallback。 */
    private Map<String, Object> persistedConfig() {
        final Map<String, Object> persistedInstance = new LinkedHashMap<>();
        persistedInstance.put("name", "glm-5.1");
        persistedInstance.put("baseUrl", "https://yq.sh-cloudwalk.com");
        persistedInstance.put("path", "/v1/chat/completions");
        persistedInstance.put("instanceId", RUNTIME_ID);
        persistedInstance.put("weight", 1);
        persistedInstance.put("status", "ACTIVE");
        // 非 DB 权威键：修复前会被实体重建静默清空
        persistedInstance.put("fallback", Map.of("enabled", true));

        final Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("adapter", "openai-compat");
        chat.put("loadBalance", new HashMap<>(Map.of("type", "round-robin", "hashAlgorithm", "sha256")));
        chat.put("rateLimit", new HashMap<>(Map.of("enabled", true, "capacity", 10)));
        chat.put("circuitBreaker", new HashMap<>(Map.of("enabled", true, "failureThreshold", 5)));
        chat.put("fallback", new HashMap<>(Map.of("enabled", true)));
        chat.put("customKey", "keep-me");
        chat.put("instances", new ArrayList<>(List.of(persistedInstance)));

        final Map<String, Object> services = new HashMap<>();
        services.put("chat", chat);

        final Map<String, Object> config = new HashMap<>();
        config.put("services", services);
        return config;
    }

    private CreateServiceInstanceRequest createRequest(final String name) {
        final CreateServiceInstanceRequest request = new CreateServiceInstanceRequest();
        request.setName(name);
        request.setBaseUrl("https://yq.sh-cloudwalk.com");
        request.setPath("/v1/chat/completions");
        return request;
    }

    private Map<String, Object> capturedFullConfig() {
        verify(configVersionManager).saveAsNewVersion(
                configCaptor.capture(), any(String.class), any(String.class));
        return configCaptor.getValue();
    }

    @Test
    @DisplayName("新增实例：服务级 rateLimit/circuitBreaker/fallback 与自定义键保留")
    void createInstance_keepsServiceLevelSubConfigs() {
        when(configurationService.getAllConfigurations()).thenReturn(persistedConfig());

        final ServiceInstanceDTO dto = manager.createInstance(CHAT_CONFIG_ID, createRequest("new-inst"));
        assertNotNull(dto);

        final Map<String, Object> chat = serviceChatOf(capturedFullConfig());

        assertEquals("keep-me", chat.get("customKey"), "服务级自定义键不得丢失");
        assertEquals(Map.of("enabled", true, "capacity", 10), chat.get("rateLimit"), "服务级限流配置不得丢失");
        assertEquals(Map.of("enabled", true, "failureThreshold", 5), chat.get("circuitBreaker"),
                "服务级熔断配置不得丢失");
        assertEquals(Map.of("enabled", true), chat.get("fallback"), "服务级回退配置不得丢失");
    }

    @Test
    @DisplayName("新增实例：DB 权威字段覆盖基线，基线 hashAlgorithm 与实例级 fallback 保留，已删实例移除")
    void createInstance_mergesInstancesAndLoadBalance() {
        // 基线里包含一个 DB 中已不存在的实例（已删除），应被移除
        final Map<String, Object> config = persistedConfig();
        final Map<String, Object> baselineChat = serviceChatOf(config);
        final Map<String, Object> stale = new LinkedHashMap<>();
        stale.put("name", "removed-inst");
        stale.put("baseUrl", "https://old.example.com");
        stale.put("instanceId", "uuid-stale");
        @SuppressWarnings("unchecked")
        final List<Map<String, Object>> baselineInstances =
                (List<Map<String, Object>>) baselineChat.get("instances");
        baselineInstances.add(stale);
        when(configurationService.getAllConfigurations()).thenReturn(config);

        manager.createInstance(CHAT_CONFIG_ID, createRequest("new-inst"));

        final Map<String, Object> mergedChat = serviceChatOf(capturedFullConfig());

        // loadBalance.type 以实体为权威，基线 hashAlgorithm 保留
        @SuppressWarnings("unchecked")
        final Map<String, Object> loadBalance = (Map<String, Object>) mergedChat.get("loadBalance");
        assertEquals("round-robin", loadBalance.get("type"));
        assertEquals("sha256", loadBalance.get("hashAlgorithm"), "基线自定义 hashAlgorithm 不得被重建值覆盖");

        // 实例成员以 DB 为权威：已删实例移除，DB 实例保留且实例级 fallback 不丢
        @SuppressWarnings("unchecked")
        final List<Map<String, Object>> instances =
                (List<Map<String, Object>>) mergedChat.get("instances");
        assertEquals(1, instances.size(), "DB 中已删除的实例应从成员列表移除");
        final Map<String, Object> instance = instances.get(0);
        assertEquals("glm-5.1", instance.get("name"));
        assertEquals(2, instance.get("weight"), "DB 权威字段（weight）应覆盖基线值");
        assertEquals(Map.of("enabled", true), instance.get("fallback"), "实例级 fallback 等非 DB 键不得丢失");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> serviceChatOf(final Map<String, Object> fullConfig) {
        return (Map<String, Object>) ((Map<String, Object>) fullConfig.get("services")).get("chat");
    }
}
