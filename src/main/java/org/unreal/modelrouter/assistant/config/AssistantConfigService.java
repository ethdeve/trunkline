/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys.ConfigKey;
import org.unreal.modelrouter.persistence.store.RuntimeConfigStore;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 助手配置统一读取入口（方案 §7，9 键全 A 类热改）。
 *
 * <p>与 {@code SavingsConfigService} 同构的分流：多副本 + Redis 时以 Redis 为事实源
 * （本地缓存 TTL ≤1s 兜底），单副本/纯 OSS 走本地 override；两者读不到时回落
 * {@link AssistantConfigKeys#defaultValue()} 静态默认。</p>
 *
 * <p><b>DB 兜底（V20）</b>：热改值写 {@link RuntimeConfigStore} 持久基线。单副本启动时
 * 灌入 {@code overrides}；多副本灌入进程级 {@code dbBaseline}，Redis miss 时命中基线
 * 并幂等回种 Redis（事实源自愈）。DB 不进请求热路径——运行期只读内存/Redis。</p>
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
    private final RuntimeConfigStore store;
    private final boolean multiReplica;
    private final Map<String, Object> overrides = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry> aCache = new ConcurrentHashMap<>();

    /** 多副本 DB 持久基线（启动从 DB 加载 + 本机写/远端广播同步），纯内存。 */
    private final Map<String, String> dbBaseline = new ConcurrentHashMap<>();

    /** 已懒读过 DB 的键（每键至多一次，避免广播丢失+Redis清空双故障下反复读库）。 */
    private final java.util.Set<String> lazyDbLoaded = ConcurrentHashMap.newKeySet();

    public AssistantConfigService(
            final ObjectProvider<StringRedisTemplate> redisProvider,
            @Value("${trunkline.cluster.replicas:1}") final int replicas,
            final RuntimeConfigStore store) {
        this.redisProvider = redisProvider;
        this.store = store;
        this.multiReplica = org.unreal.modelrouter.common.cluster.MultiReplicaSharedStateGate
                .detectMultiReplica(replicas, System.getenv());
    }

    /**
     * 启动完成后从 DB 兜底层加载本域热改值（fail-soft，不阻断启动）。
     *
     * <p>监听 {@link ApplicationReadyEvent} 而非 {@code @PostConstruct}：Flyway/JPA 就绪更晚。
     * 单副本灌入 overrides；多副本灌入 dbBaseline（不灌 aCache——它只有 1s TTL，预填即蒸发）。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void loadFromDb() {
        try {
            for (final Map.Entry<String, String> row : store.loadAll().entrySet()) {
                final String key = row.getKey();
                if (!key.startsWith(RuntimeConfigStore.ASSISTANT_PREFIX)) {
                    continue;
                }
                if (multiReplica) {
                    dbBaseline.put(key, row.getValue());
                } else {
                    overrides.put(key, row.getValue());
                }
            }
        } catch (final RuntimeException e) {
            log.warn("助手配置 DB 兜底加载失败，保持静态默认: {}", e.toString());
        }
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
        set(key, value, null);
    }

    /**
     * 写 A 类键（带操作者，用于 DB 兜底行的 updated_by）。
     *
     * <p>单副本：先写 DB 再改内存（D1，DB 失败则整体拒绝、内存不留半态）；
     * 多副本：Redis 在前、DB 在后（D3，DB 失败不回滚 Redis，仅 warn 缺基线）。</p>
     */
    public void set(final ConfigKey key, final Object value, final String updatedBy) {
        final String text = String.valueOf(value);
        if (multiReplica) {
            final StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) {
                throw new IllegalStateException("REDIS_UNAVAILABLE");
            }
            redis.opsForValue().set(REDIS_PREFIX + key.fullKey(), text);
            aCache.put(key.fullKey(), new CacheEntry(text, System.currentTimeMillis()));
            dbBaseline.put(key.fullKey(), text);
            try {
                store.save(key.fullKey(), text, updatedBy);
            } catch (final RuntimeException e) {
                log.warn("助手配置 {} 多副本 DB 基线写入失败（Redis 已生效，仅缺重启基线）: {}",
                        key.fullKey(), e.toString());
            }
        } else {
            store.save(key.fullKey(), text, updatedBy);
            overrides.put(key.fullKey(), text);
        }
    }

    /** 清空运行时覆盖（回滚点，仅供测试/运维）：同步清 DB 行与多副本基线。 */
    public void clearOverrides() {
        overrides.clear();
        aCache.clear();
        dbBaseline.clear();
        lazyDbLoaded.clear();
        store.deleteByPrefix(RuntimeConfigStore.ASSISTANT_PREFIX);
    }

    /**
     * 远端副本热改广播到达时刷新本副本缓存（由 AssistantConfigChangeBus 调用）。
     *
     * <p>多副本：Redis 为事实源，写 dbBaseline + aCache（不再写 overrides——多副本 resolve
     * 不读它，属死状态），与本机写路径保持 dbBaseline 一致；单副本：维持 overrides。</p>
     */
    public void refreshFromRemote(final String fullKey, final String value) {
        if (fullKey == null || !AssistantConfigKeys.BY_FULL_KEY.containsKey(fullKey)) {
            return;
        }
        aCache.put(fullKey, new CacheEntry(value, System.currentTimeMillis()));
        if (multiReplica) {
            dbBaseline.put(fullKey, value);
        } else {
            overrides.put(fullKey, value);
        }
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
                final String raw = redis.opsForValue().get(REDIS_PREFIX + fullKey);
                if (raw != null) {
                    aCache.put(fullKey, new CacheEntry(raw, System.currentTimeMillis()));
                    return raw;
                }
                // Redis 正常但键不存在 → 查进程级 DB 基线（纯内存），命中则幂等回种 Redis
                final String baseline = dbBaseline.get(fullKey);
                if (baseline != null) {
                    reseedRedis(redis, fullKey, baseline);
                    return baseline;
                }
                // dbBaseline 也 miss → 每键懒读一次 DB 并缓存（关闭双故障窗口）
                if (lazyDbLoaded.add(fullKey)) {
                    final Optional<String> persisted = store.get(fullKey);
                    if (persisted.isPresent()) {
                        final String value = persisted.get();
                        dbBaseline.put(fullKey, value);
                        reseedRedis(redis, fullKey, value);
                        return value;
                    }
                }
                return null;
            } catch (final RuntimeException e) {
                log.warn("多副本助手配置 {} 读取/回种失败，回落静态默认: {}", fullKey, e.toString());
                return null;
            }
        }
        return overrides.get(fullKey);
    }

    /** Redis 键被裸删后，用 DB 基线值幂等回种（多副本同时回种同值，无竞态危害）。 */
    private void reseedRedis(final StringRedisTemplate redis, final String fullKey, final String value) {
        try {
            redis.opsForValue().set(REDIS_PREFIX + fullKey, value);
            aCache.put(fullKey, new CacheEntry(value, System.currentTimeMillis()));
        } catch (final RuntimeException e) {
            log.warn("多副本助手配置 {} 回种 Redis 失败（下次 miss 重试）: {}", fullKey, e.toString());
        }
    }

    private record CacheEntry(String value, long writtenAt) {
        boolean expired() {
            return System.currentTimeMillis() - writtenAt > A_CACHE_TTL_MS;
        }
    }
}
