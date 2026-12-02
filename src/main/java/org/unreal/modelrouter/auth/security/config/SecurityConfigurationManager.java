package org.unreal.modelrouter.auth.security.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.auth.security.config.properties.JwtConfig;
import org.unreal.modelrouter.auth.security.config.properties.SanitizationConfig;
import org.unreal.modelrouter.auth.security.config.properties.SecurityProperties;
import org.unreal.modelrouter.auth.security.model.SanitizationRule;
import org.unreal.modelrouter.config.cluster.ConfigChangePublisher;
import org.unreal.modelrouter.persistence.store.ConfigVersionAllocator;
import org.unreal.modelrouter.persistence.store.StoreManager;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 安全配置管理器
 * 参考 ConfigurationService 的实现模式，提供完整的安全配置管理功能
 * 支持配置的增删改查和版本管理
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecurityConfigurationManager implements SecurityConfigurationService {

    private final SecurityProperties securityProperties;
    private final StoreManager storeManager;
    private final SecurityConfigMergeService configMergeService;
    private final ApplicationEventPublisher eventPublisher;
    private final SecurityConfigurationValidator validator;

    private static final String SECURITY_CONFIG_KEY = "security-config";

    /** P19 安全配置版本线：版本分配器，可选注入以兼容既有单测构造器（与 ApiKeyConfigManager 同款）。 */
    @Autowired(required = false)
    private ConfigVersionAllocator versionAllocator;

    /** P19：事务模板。allocate() 要求活动事务（MANDATORY），Mono 回调里无法靠方法级 @Transactional 覆盖。 */
    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    /** P19：跨副本广播入口，可选注入（无事务环境退化为立即发布，见 publishConfigChanged 契约）。 */
    @Autowired(required = false)
    private ConfigChangePublisher changePublisher;

    /** 脱敏配置 POJO ↔ Map 转换（可选注入；手工构造的测试桩回退字段初始值）。 */
    @Autowired(required = false)
    private ObjectMapper objectMapper = new ObjectMapper();

    // ==================== 版本管理 ====================

    /**
     * 获取所有安全配置版本号
     * @return 版本号列表
     */
    public List<Integer> getAllSecurityVersions() {
        return storeManager.getConfigVersions(SECURITY_CONFIG_KEY);
    }

    /**
     * 获取指定版本的安全配置
     * @param version 版本号，0表示YAML原始配置
     * @return 配置内容
     */
    public Map<String, Object> getSecurityVersionConfig(final int version) {
        if (version == 0) {
            return configMergeService.getDefaultSecurityConfig(); // YAML 原始配置
        }
        return storeManager.getConfigByVersion(SECURITY_CONFIG_KEY, version);
    }

    /**
     * 保存当前安全配置为新版本
     *
     * <p>P19 安全配置版本线：版本号从 {@code config_version_counter} 计数器表在事务内
     * 原子分配（多副本不撞号），快照 + v0 双写，事务提交后广播 {@code config.changed}
     * 事件——其它副本由 {@code ClusterConfigSyncService#syncSecurityConfigs()} 轮询/
     * 事件驱动刷新运行时配置。测试桩未注入分配器/事务模板时回退旧算法（快照 max+1），
     * 与 ConfigVersionManager#allocateVersion 的兼容策略一致。</p>
     *
     * @param config 配置内容
     * @return 新版本号
     */
    public int saveSecurityAsNewVersion(final Map<String, Object> config) {
        if (transactionTemplate != null && versionAllocator != null) {
            final Integer version = transactionTemplate.execute(status -> persistSecurityVersion(config));
            return version != null ? version : getCurrentSecurityVersion();
        }
        // 无事务环境（单测桩/无 JPA 装配）：直接走回退算法，广播退化为立即发布
        return persistSecurityVersion(config);
    }

    /** 实际持久化：计数器分配（或回退算法）→ 快照 + v0 双写 → 广播。 */
    private int persistSecurityVersion(final Map<String, Object> config) {
        final int version = versionAllocator != null
                ? versionAllocator.allocate(SECURITY_CONFIG_KEY)
                : getNextSecurityVersion();
        storeManager.saveConfigVersion(SECURITY_CONFIG_KEY, config, version);
        // P19 盲区整改（2026-12-02）：此前只追加快照不写 v0 当前行（双写残缺，
        // 清点附件 ②），版本前进但运行时读的 v0 仍是旧值。补齐与
        // ConfigVersionManager/ApiKeyConfigManager 一致的「快照 + v0」双写范式。
        storeManager.saveConfig(SECURITY_CONFIG_KEY, new HashMap<>(config));
        if (changePublisher != null) {
            changePublisher.publishConfigChanged("security-config");
        }
        log.info("已保存安全配置为新版本：{}", version);
        return version;
    }

    /**
     * 应用指定版本的安全配置
     * @param version 版本号
     */
    public void applySecurityVersion(final int version) {
        Map<String, Object> config = getSecurityVersionConfig(version);
        if (config == null) {
            throw new IllegalArgumentException("安全配置版本不存在: " + version);
        }
        
        // 验证配置
        if (!validateSecurityConfig(config)) {
            throw new IllegalArgumentException("安全配置版本 " + version + " 验证失败");
        }
        
        storeManager.saveConfig(SECURITY_CONFIG_KEY, new HashMap<>(config));
        refreshSecurityRuntimeConfig(config);
        
        log.info("已应用安全配置版本：{}", version);
    }

    /**
     * 获取当前最新安全配置版本号
     * @return 当前版本号
     */
    public int getCurrentSecurityVersion() {
        List<Integer> versions = getAllSecurityVersions();
        return versions.isEmpty() ? 0 : versions.stream().mapToInt(Integer::intValue).max().orElse(0);
    }

    /**
     * 获取下一个版本号（P19 回退算法：仅测试桩未注入计数器分配器时使用，
     * 生产路径一律走 {@link ConfigVersionAllocator}，见 saveSecurityAsNewVersion）。
     * @return 下一个版本号
     */
    private int getNextSecurityVersion() {
        return getAllSecurityVersions().stream().max(Integer::compareTo).orElse(0) + 1;
    }

    // ==================== SecurityConfigurationService 实现 ====================

    @Override
    public Mono<Void> updateApiKeys(final List<ApiKey> apiKeys) {
        return Mono.fromRunnable(() -> {
            log.info("更新API Keys配置，数量: {}", apiKeys.size());
            
            try {
                // 获取当前配置
                Map<String, Object> currentConfig = getCurrentPersistedSecurityConfig();
                
                // 更新API Keys配置
                Map<String, Object> apiKeyConfig = getOrCreateApiKeyConfig(currentConfig);
                apiKeyConfig.put("keys", apiKeys);
                
                // 保存为新版本
                saveSecurityAsNewVersion(currentConfig);
                
                // 更新内存中的配置
                securityProperties.getApiKey().setKeys(apiKeys);
                
                // 发布配置变更事件
                publishConfigurationChangeEvent("api-keys", null, apiKeys);
                
                log.info("API Keys配置更新成功");
                
            } catch (Exception e) {
                log.error("更新API Keys配置失败", e);
                throw new RuntimeException("更新API Keys配置失败", e);
            }
        }).then();
    }

    @Override
    public Mono<Void> updateSanitizationRules(final List<SanitizationRule> rules) {
        return Mono.fromRunnable(() -> {
            log.info("更新脱敏规则配置，数量: {}", rules.size());
            
            try {
                // 获取当前配置
                Map<String, Object> currentConfig = getCurrentPersistedSecurityConfig();
                
                // 更新脱敏规则配置
                Map<String, Object> sanitizationConfig = getOrCreateSanitizationConfig(currentConfig);
                sanitizationConfig.put("rules", rules);
                
                // 保存为新版本
                saveSecurityAsNewVersion(currentConfig);
                
                // 发布配置变更事件
                publishConfigurationChangeEvent("sanitization-rules", null, rules);
                
                log.info("脱敏规则配置更新成功");
                
            } catch (Exception e) {
                log.error("更新脱敏规则配置失败", e);
                throw new RuntimeException("更新脱敏规则配置失败", e);
            }
        }).then();
    }

    @Override
    public Mono<Void> updateJwtConfig(final JwtConfig jwtConfig) {
        return Mono.fromRunnable(() -> {
            log.info("更新JWT配置");
            
            try {
                // 验证JWT配置
                validateJwtConfig(jwtConfig);
                
                // 获取当前配置
                Map<String, Object> currentConfig = getCurrentPersistedSecurityConfig();
                
                // 记录变更前的值
                JwtConfig oldConfig = copyJwtConfig(securityProperties.getJwt());
                
                // 更新JWT配置
                Map<String, Object> jwtConfigMap = convertJwtConfigToMap(jwtConfig);
                currentConfig.put("jwt", jwtConfigMap);
                
                // 保存为新版本
                saveSecurityAsNewVersion(currentConfig);
                
                // 更新内存中的配置
                updateJwtConfigProperties(jwtConfig);
                
                // 发布配置变更事件
                publishConfigurationChangeEvent("jwt-config", oldConfig, jwtConfig);
                
                log.info("JWT配置更新成功");
                
            } catch (Exception e) {
                log.error("更新JWT配置失败", e);
                throw new RuntimeException("更新JWT配置失败", e);
            }
        }).then();
    }

    @Override
    public Mono<SecurityProperties> getCurrentConfiguration() {
        return Mono.fromCallable(() -> {
            log.debug("获取当前安全配置");
            return copySecurityProperties(securityProperties);
        });
    }

    @Override
    public Mono<Boolean> validateConfiguration(final SecurityProperties properties) {
        return Mono.fromCallable(() -> {
            log.debug("验证安全配置");
            
            try {
                SecurityConfigurationValidator.ValidationResult result = 
                        validator.validateConfiguration(properties);
                
                if (!result.isValid()) {
                    log.warn("安全配置验证失败: {}", result.getErrors());
                }
                
                return result.isValid();
                
            } catch (Exception e) {
                log.warn("安全配置验证失败", e);
                return false;
            }
        });
    }

    @Override
    public Mono<Void> reloadConfiguration() {
        return Mono.fromRunnable(() -> {
            log.info("重新加载安全配置");
            try {
                reloadRuntimeFromSharedStore();
            } catch (Exception e) {
                log.error("重新加载安全配置失败", e);
                throw new RuntimeException("重新加载安全配置失败", e);
            }
        }).then();
    }

    /**
     * 从共享库重载安全配置到本副本运行时（同步语义）。
     *
     * <p>P19 安全配置版本线：其它副本由 {@code ClusterConfigSyncService#syncSecurityConfigs()}
     * 检测到版本前进后调用本方法（复用 reloadConfiguration 的合并→刷运行时→发事件链路），
     * 与写入副本自身的行为保持一致。</p>
     */
    public void reloadRuntimeFromSharedStore() {
        Map<String, Object> latestConfig = configMergeService.getMergedSecurityConfig();
        refreshSecurityRuntimeConfig(latestConfig);

        // 发布配置重新加载事件
        publishConfigurationChangeEvent("config-reload", null, securityProperties);

        log.info("安全配置重新加载完成");
    }

    /**
     * 将当前运行时脱敏配置（SecurityProperties.sanitization）持久化为
     * security-config 新版本。
     *
     * <p>控制台脱敏热更接口（SanitizationConfigController PUT）的落库入口：
     * 写副本先改内存再调本方法，走 {@link #saveSecurityAsNewVersion} 的
     * 「计数器分配 + 快照/v0 双写 + 事务提交后广播」链路；其它副本由
     * ClusterConfigSyncService#syncSecurityConfigs() 检测版本前进后经
     * {@link #reloadRuntimeFromSharedStore()} 应用回 SecurityProperties，
     * 并由 DefaultSanitizationService 的事件监听器重建规则。</p>
     */
    public void persistSanitizationRuntime() {
        final Map<String, Object> currentConfig = getCurrentPersistedSecurityConfig();
        currentConfig.put("sanitization",
                objectMapper.convertValue(securityProperties.getSanitization(), Map.class));
        saveSecurityAsNewVersion(currentConfig);
    }

    @Override
    public Mono<List<SecurityConfigurationChangeEvent>> getConfigurationHistory(final int limit) {
        return Mono.fromCallable(() -> {
            log.debug("获取安全配置变更历史，限制数量: {}", limit);
            
            // 这里可以从版本历史中构建变更事件列表
            // 暂时返回空列表
            return List.of();
        });
    }

    // ==================== 辅助方法 ====================

    /**
     * 获取当前持久化的安全配置
     */
    private Map<String, Object> getCurrentPersistedSecurityConfig() {
        Map<String, Object> config = configMergeService.getPersistedSecurityConfig();
        if (config.isEmpty()) {
            // 如果没有持久化配置，使用默认配置
            config = configMergeService.getDefaultSecurityConfig();
        }
        return new HashMap<>(config);
    }

    /**
     * 获取或创建API Key配置
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> getOrCreateApiKeyConfig(final Map<String, Object> config) {
        return (Map<String, Object>) config.computeIfAbsent("apiKey", k -> new HashMap<>());
    }

    /**
     * 获取或创建脱敏配置
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> getOrCreateSanitizationConfig(final Map<String, Object> config) {
        return (Map<String, Object>) config.computeIfAbsent("sanitization", k -> new HashMap<>());
    }

    /**
     * 验证安全配置
     */
    private boolean validateSecurityConfig(final Map<String, Object> config) {
        try {
            // 这里可以添加具体的验证逻辑
            return config != null && !config.isEmpty();
        } catch (Exception e) {
            log.error("验证安全配置失败", e);
            return false;
        }
    }

    /**
     * 刷新运行时安全配置
     */
    private void refreshSecurityRuntimeConfig(final Map<String, Object> config) {
        try {
            // 更新SecurityProperties中的配置
            updateSecurityPropertiesFromMap(config);
            
            log.debug("运行时安全配置已刷新");
        } catch (Exception e) {
            log.warn("刷新运行时安全配置失败", e);
        }
    }

    /**
     * 从Map更新SecurityProperties
     */
    @SuppressWarnings("unchecked")
    private void updateSecurityPropertiesFromMap(final Map<String, Object> config) {
        // 更新API Key配置
        if (config.containsKey("apiKey")) {
            Map<String, Object> apiKeyConfig = (Map<String, Object>) config.get("apiKey");
            if (apiKeyConfig.containsKey("keys")) {
                List<ApiKey> keys = (List<ApiKey>) apiKeyConfig.get("keys");
                securityProperties.getApiKey().setKeys(keys);
            }
        }
        
        // 更新JWT配置
        if (config.containsKey("jwt")) {
            Map<String, Object> jwtConfig = (Map<String, Object>) config.get("jwt");
            updateJwtConfigFromMap(jwtConfig);
        }

        // 更新脱敏配置（P19 安全配置版本线，跨副本同步侧）：控制台 PUT 落库后，
        // 其它副本经 reloadRuntimeFromSharedStore 把快照应用回 SecurityProperties，
        // 规则重建由 DefaultSanitizationService 的 config-reload 事件监听器完成
        if (config.containsKey("sanitization")) {
            Map<String, Object> sanitizationMap = (Map<String, Object>) config.get("sanitization");
            securityProperties.setSanitization(
                    objectMapper.convertValue(sanitizationMap, SanitizationConfig.class));
        }

        // 可以继续添加其他配置的更新逻辑
    }

    /**
     * 从Map更新JWT配置
     */
    private void updateJwtConfigFromMap(final Map<String, Object> jwtConfigMap) {
        JwtConfig jwtConfig = securityProperties.getJwt();
        
        if (jwtConfigMap.containsKey("enabled")) {
            jwtConfig.setEnabled((Boolean) jwtConfigMap.get("enabled"));
        }
        if (jwtConfigMap.containsKey("secret")) {
            jwtConfig.setSecret((String) jwtConfigMap.get("secret"));
        }
        if (jwtConfigMap.containsKey("algorithm")) {
            jwtConfig.setAlgorithm((String) jwtConfigMap.get("algorithm"));
        }
        // 继续添加其他字段的更新
    }

    /**
     * 将JWT配置转换为Map
     */
    private Map<String, Object> convertJwtConfigToMap(final JwtConfig jwtConfig) {
        Map<String, Object> map = new HashMap<>();
        map.put("enabled", jwtConfig.isEnabled());
        map.put("secret", jwtConfig.getSecret());
        map.put("algorithm", jwtConfig.getAlgorithm());
        map.put("expirationMinutes", jwtConfig.getExpirationMinutes());
        map.put("refreshExpirationDays", jwtConfig.getRefreshExpirationDays());
        map.put("issuer", jwtConfig.getIssuer());
        map.put("blacklistEnabled", jwtConfig.isBlacklistEnabled());
        return map;
    }

    /**
     * 验证JWT配置
     */
    private void validateJwtConfig(final JwtConfig jwtConfig) {
        if (jwtConfig.isEnabled()) {
            if (jwtConfig.getSecret() == null || jwtConfig.getSecret().length() < 32) {
                throw new IllegalArgumentException("JWT密钥长度至少32个字符；请设置环境变量 JWT_SECRET（可用 openssl rand -base64 32 或镜像内置 --generate-key 生成）");
            }
            if (jwtConfig.getExpirationMinutes() <= 0) {
                throw new IllegalArgumentException("JWT过期时间必须大于0");
            }
        }
    }

    /**
     * 复制JWT配置
     */
    private JwtConfig copyJwtConfig(final JwtConfig source) {
        JwtConfig copy = new JwtConfig();
        copy.setEnabled(source.isEnabled());
        copy.setSecret(source.getSecret());
        copy.setAlgorithm(source.getAlgorithm());
        copy.setExpirationMinutes(source.getExpirationMinutes());
        copy.setRefreshExpirationDays(source.getRefreshExpirationDays());
        copy.setIssuer(source.getIssuer());
        copy.setBlacklistEnabled(source.isBlacklistEnabled());
        return copy;
    }

    /**
     * 更新JWT配置属性
     */
    private void updateJwtConfigProperties(final JwtConfig newConfig) {
        JwtConfig current = securityProperties.getJwt();
        current.setEnabled(newConfig.isEnabled());
        current.setSecret(newConfig.getSecret());
        current.setAlgorithm(newConfig.getAlgorithm());
        current.setExpirationMinutes(newConfig.getExpirationMinutes());
        current.setRefreshExpirationDays(newConfig.getRefreshExpirationDays());
        current.setIssuer(newConfig.getIssuer());
        current.setBlacklistEnabled(newConfig.isBlacklistEnabled());
    }

    /**
     * 复制SecurityProperties
     */
    private SecurityProperties copySecurityProperties(final SecurityProperties source) {
        // 这里可以实现深拷贝逻辑
        // 暂时返回原对象
        return source;
    }

    /**
     * 发布配置变更事件
     */
    private void publishConfigurationChangeEvent(
            final String configType, final Object oldValue,
            final Object newValue) {
        try {
            SecurityConfigurationChangeEvent event = new SecurityConfigurationChangeEvent(
                this, 
                "change-" + System.currentTimeMillis(), 
                configType, 
                oldValue, 
                newValue
            );
            eventPublisher.publishEvent(event);
            log.debug("已发布安全配置变更事件: {}", configType);
        } catch (Exception e) {
            log.warn("发布安全配置变更事件失败", e);
        }
    }
}