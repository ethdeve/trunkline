/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys.ConfigKey;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 助手配置统一读取入口（方案 §7，9 键全 A 类热改）。
 *
 * <p>与 {@code SavingsConfigService} 同构的分流：多副本 + Redis 时以 Redis 为事实源
 * （本地缓存 TTL ≤1s 兜底），单副本/纯 OSS 走本地 override；两者读不到时回落
 * {@link AssistantConfigKeys#defaultValue()} 静态默认。</p>
 *
 * <p><b>不复用 SavingsConfigService</b>：那是节降域专用（键表、fail-safe 语义都绑定
 * 节降键）。assistant 是独立域，本类只认 {@link AssistantConfigKeys}。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantConfigService {

    private static final long A_CACHE_TTL_MS = 1000L;
    private static final String REDIS_PREFIX = "assistant:config:";

    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final boolean multiReplica;
    private final Map<String, Object> overrides = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry> aCache = new ConcurrentHashMap<>();

    public AssistantConfigService(
            final ObjectProvider<StringRedisTemplate> redisProvider,
            @Value("${trunkline.cluster.replicas:1}") final int replicas) {
        this.redisProvider = redisProvider;
        this.multiReplica = org.unreal.modelrouter.common.cluster.MultiReplicaSharedStateGate
                .detectMultiReplica(replicas, System.getenv());
    }

    /** 读字符串：覆盖值优先，无覆盖回落静态默认。 */
    public String get(final ConfigKey key) {
        final Object v = resolve(key.fullKey());
        return v != null ? v.toString() : key.defaultValue();
    }

    public String get(final String fullKey) {
        final ConfigKey key = AssistantConfigKeys.BY_FULL_KEY.get(fullKey);
        if (key == null) {
            throw new IllegalArgumentException("UNKNOWN_KEY: " + fullKey);
        }
        return get(key);
    }

    public boolean getBool(final ConfigKey key) {
        return Boolean.parseBoolean(get(key));
    }

    public int getInt(final ConfigKey key) {
        try {
            return Integer.parseInt(get(key));
        } catch (final NumberFormatException e) {
            log.warn("助手配置键 {} 值非法，回落默认 {}", key.fullKey(), key.defaultValue());
            return Integer.parseInt(key.defaultValue());
        }
    }

    /** 总闸：默认关。主入口与元端点分流都读这里。 */
    public boolean isEnabled() {
        return getBool(AssistantConfigKeys.ENABLED);
    }

    /** 写 A 类键（多副本走 Redis + 广播由配置变更端点负责，此处只落值）。 */
    public void set(final ConfigKey key, final Object value) {
        if (multiReplica) {
            final StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) {
                throw new IllegalStateException("REDIS_UNAVAILABLE");
            }
            redis.opsForValue().set(REDIS_PREFIX + key.fullKey(), String.valueOf(value));
            aCache.put(key.fullKey(), new CacheEntry(String.valueOf(value), System.currentTimeMillis()));
        } else {
            overrides.put(key.fullKey(), value);
        }
    }

    /** 清空运行时覆盖（回滚点，仅供测试/运维）。 */
    public void clearOverrides() {
        overrides.clear();
        aCache.clear();
    }

    /**
     * 远端副本热改广播到达时刷新本副本缓存（由 AssistantConfigChangeBus 调用）。
     *
     * <p>多副本 Redis 为事实源，本方法只刷新 TTL 缓存条目以加速；
     * 单副本本地 override 同样更新，保证广播链路在两种部署形态下都能自洽。</p>
     */
    public void refreshFromRemote(final String fullKey, final String value) {
        if (fullKey == null || !AssistantConfigKeys.BY_FULL_KEY.containsKey(fullKey)) {
            return;
        }
        aCache.put(fullKey, new CacheEntry(value, System.currentTimeMillis()));
        overrides.put(fullKey, value);
    }

    private Object resolve(final String fullKey) {
        if (multiReplica) {
            final CacheEntry cached = aCache.get(fullKey);
            if (cached != null && !cached.expired()) {
                return cached.value();
            }
            final StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) {
                log.warn("多副本助手配置 {} Redis 不可用，回落静态默认", fullKey);
                return null;
            }
            try {
                return redis.opsForValue().get(REDIS_PREFIX + fullKey);
            } catch (final RuntimeException e) {
                log.warn("多副本助手配置 {} 读取 Redis 失败，回落静态默认: {}", fullKey, e.toString());
                return null;
            }
        }
        return overrides.get(fullKey);
    }

    private record CacheEntry(String value, long writtenAt) {
        boolean expired() {
            return System.currentTimeMillis() - writtenAt > A_CACHE_TTL_MS;
        }
    }
}
