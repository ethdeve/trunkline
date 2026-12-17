/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.store;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.persistence.jpa.entity.RuntimeConfigEntity;
import org.unreal.modelrouter.persistence.jpa.repository.RuntimeConfigRepository;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 运行时配置 DB 兜底层门面（V20，唯一读写出口）。
 *
 * <p>覆盖 5 处热改面的重启丢失问题：assistant 9 键、节降 A4+B21 键、配额 6 字段、
 * 响应缓存 4 字段。<b>DB 不进请求热路径</b>——运行期读内存/Redis，DB 只在启动时
 * {@link #loadAll()} 一次灌入，另在「Redis 清空 + dbBaseline miss」异常路径懒读一次。</p>
 *
 * <p><b>安全不变式</b>：白名单式放行——只接受已知域前缀，其它键（含
 * {@code security.api-keys} / {@code security-config} 等敏感键）一律
 * {@code RUNTIME_CONFIG_KEY_FORBIDDEN} 拒绝，杜绝密钥/令牌落库。默认放行面可用
 * {@code trunkline.runtime-config.allow-prefixes} 覆盖。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public class RuntimeConfigStore {

    /** assistant 域键前缀（与 AssistantConfigKeys.PREFIX 一致）。 */
    public static final String ASSISTANT_PREFIX = "trunkline.assistant.";
    /** 节降域键前缀（与 SavingsConfigKeys.PREFIX 一致）。 */
    public static final String SAVINGS_PREFIX = "trunkline.savings.";
    /** 配额热改域快照行键。 */
    public static final String QUOTA_HOT = "quota.hot";
    /** 响应缓存热改域快照行键。 */
    public static final String RESPONSE_CACHE_HOT = "response-cache.hot";

    private static final List<String> DEFAULT_ALLOW_PREFIXES =
            List.of(ASSISTANT_PREFIX, SAVINGS_PREFIX, QUOTA_HOT, RESPONSE_CACHE_HOT);

    private final RuntimeConfigRepository repository;
    private final List<String> allowPrefixes;

    public RuntimeConfigStore(final RuntimeConfigRepository repository,
                              @Value("${trunkline.runtime-config.allow-prefixes:}") final String configuredPrefixes) {
        this.repository = repository;
        this.allowPrefixes = configuredPrefixes == null || configuredPrefixes.isBlank()
                ? DEFAULT_ALLOW_PREFIXES
                : parsePrefixes(configuredPrefixes);
    }

    /**
     * 启动加载：fail-soft 返回全部行（调用方按自己的键前缀过滤）；读库失败返回空 map、
     * 保持静态默认，不阻断启动（与 LoginGuard seedIfEmpty 一致）。
     */
    @Transactional(readOnly = true)
    public Map<String, String> loadAll() {
        try {
            final Map<String, String> rows = new LinkedHashMap<>();
            for (final RuntimeConfigEntity entity : repository.findAll()) {
                rows.put(entity.getConfigKey(), entity.getConfigValue());
            }
            return rows;
        } catch (final RuntimeException e) {
            log.warn("运行时配置兜底加载失败，保持静态默认: {}", e.toString());
            return Map.of();
        }
    }

    /** 懒兜底读：仅用于「Redis 清空 + dbBaseline miss」异常路径，每键至多一次。 */
    @Transactional(readOnly = true)
    public Optional<String> get(final String key) {
        requireAllowed(key);
        try {
            return repository.findById(key).map(RuntimeConfigEntity::getConfigValue);
        } catch (final RuntimeException e) {
            log.warn("运行时配置兜底读失败 key={}: {}", key, e.toString());
            return Optional.empty();
        }
    }

    /**
     * 写入（upsert）。写失败抛 {@code RUNTIME_CONFIG_PERSIST_FAILED}（默认 500，语义正确）；
     * 白名单拒绝属调用方编程错误，显式 400。
     */
    @Transactional
    public void save(final String key, final String value, final String updatedBy) {
        requireAllowed(key);
        try {
            final RuntimeConfigEntity entity = repository.findById(key)
                    .orElseGet(() -> RuntimeConfigEntity.builder().configKey(key).build());
            entity.setConfigValue(value);
            entity.setUpdatedBy(updatedBy);
            entity.setUpdatedAt(LocalDateTime.now());
            repository.save(entity);
        } catch (final RuntimeException e) {
            throw ApiException.of("RUNTIME_CONFIG_PERSIST_FAILED",
                    "运行时配置持久化失败 key=" + key + ": " + e.getMessage());
        }
    }

    /** 删除单行（单键回滚点）。 */
    @Transactional
    public void delete(final String key) {
        requireAllowed(key);
        try {
            repository.deleteById(key);
        } catch (final RuntimeException e) {
            log.warn("运行时配置兜底删除失败 key={}: {}", key, e.toString());
        }
    }

    /** 按前缀删除（clearOverrides 回滚点：同步清空该域 DB 行）。 */
    @Transactional
    public void deleteByPrefix(final String prefix) {
        requireAllowed(prefix);
        try {
            repository.deleteByConfigKeyStartingWith(prefix);
        } catch (final RuntimeException e) {
            log.warn("运行时配置兜底前缀删除失败 prefix={}: {}", prefix, e.toString());
        }
    }

    private void requireAllowed(final String key) {
        if (key == null || key.isBlank()) {
            throw ApiException.of("RUNTIME_CONFIG_KEY_FORBIDDEN", "运行时配置键不能为空", HttpStatus.BAD_REQUEST);
        }
        for (final String prefix : allowPrefixes) {
            if (key.equals(prefix) || key.startsWith(prefix)) {
                return;
            }
        }
        throw ApiException.of("RUNTIME_CONFIG_KEY_FORBIDDEN",
                "运行时配置键不在白名单: " + key, HttpStatus.BAD_REQUEST);
    }

    private static List<String> parsePrefixes(final String configured) {
        final String[] parts = configured.split(",");
        final java.util.List<String> result = new java.util.ArrayList<>();
        for (final String part : parts) {
            final String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result.isEmpty() ? DEFAULT_ALLOW_PREFIXES : List.copyOf(result);
    }
}
