package org.unreal.modelrouter.savings.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.ConfigKey;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.Tier;

import java.math.BigDecimal;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 节降成本开关统一读取入口（C0.1）。
 *
 * <p>所有切片读 A/B 类键一律走本服务，禁止直接注入 {@link SavingsProperties}
 * （它只是 yml 默认值载体）。C 类冷生效键可直接注入 properties。</p>
 *
 * <p><b>A 类按部署形态分流</b>（v1.3 M1 拍板）：</p>
 * <ul>
 *   <li>多副本 + 集群事件启用：Redis 为事实源，本地缓存 TTL ≤1s 兜底拉取；
 *       Redis 不可用时读回落安全默认值、写拒绝。</li>
 *   <li>单副本 / 纯 OSS：走 {@link SavingsRuntimeOverride} 本地覆盖，写允许、本机立即生效。</li>
 * </ul>
 *
 * <p><b>安全默认值分层</b>：yml 静态默认（kill-switch=LIVE）与运行时读不到时的
 * fail-safe（枚举键=HUMAN_ONLY；routing.enabled=false；price-guard.enabled=true）
 * 是两个层次，不矛盾。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class SavingsConfigService {

    /** A 类本地缓存 TTL（多副本读侧兜底≤1s）。 */
    private static final long A_CACHE_TTL_MS = 1000L;

    /** Redis 故障哨兵：区别于「Redis 正常但键不存在」（后者回落 yml 静态默认）。 */
    private static final Object REDIS_FAILURE = new Object();

    private final SavingsProperties properties;
    private final SavingsRuntimeOverride overrides;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final boolean multiReplica;
    private final boolean clusterEventsEnabled;

    /** A 类本地缓存：fullKey → (值, 写入时刻_ms)。 */
    private final ConcurrentHashMap<String, CacheEntry> aCache = new ConcurrentHashMap<>();

    public SavingsConfigService(final SavingsProperties properties,
                                final SavingsRuntimeOverride overrides,
                                final ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                @Value("${trunkline.cluster.replicas:1}") final int replicas,
                                @Value("${trunkline.cluster.events.enabled:false}")
                                final boolean clusterEventsEnabled) {
        this.properties = properties;
        this.overrides = overrides;
        this.redisTemplateProvider = redisTemplateProvider;
        this.clusterEventsEnabled = clusterEventsEnabled;
        // replicas 已由 prod overlay 的 ${TRUNKLINE_REPLICAS:1} 解析；K8s 环境探测兜底。
        this.multiReplica = org.unreal.modelrouter.common.cluster.MultiReplicaSharedStateGate
                .detectMultiReplica(replicas, System.getenv());
    }

    // ========== 统一读入口 ==========

    /** 读 bool：覆盖值优先，无覆盖按键回落 properties 默认值。 */
    public boolean getBool(final String fullKey) {
        final Object v = resolve(fullKey);
        if (v == REDIS_FAILURE) {
            return failSafeBool(fullKey);
        }
        return v != null ? parseBool(v) : defaultBool(fullKey);
    }

    /** 读 int：覆盖值优先，无覆盖按键回落 properties 默认值。 */
    public int getInt(final String fullKey) {
        final Object v = resolve(fullKey);
        if (v == REDIS_FAILURE) {
            return defaultInt(fullKey);
        }
        return v != null ? Integer.parseInt(v.toString()) : defaultInt(fullKey);
    }

    /** 读 BigDecimal：覆盖值优先，无覆盖按键回落 properties 默认值。 */
    public BigDecimal getBigDecimal(final String fullKey) {
        final Object v = resolve(fullKey);
        if (v == REDIS_FAILURE) {
            return defaultBigDecimal(fullKey);
        }
        return v != null ? new BigDecimal(v.toString()) : defaultBigDecimal(fullKey);
    }

    /** 读 double：覆盖值优先，无覆盖按键回落 properties 默认值。 */
    public double getDouble(final String fullKey) {
        final Object v = resolve(fullKey);
        if (v == REDIS_FAILURE) {
            return defaultDouble(fullKey);
        }
        return v != null ? Double.parseDouble(v.toString()) : defaultDouble(fullKey);
    }

    /** 读枚举字符串：覆盖值优先，无覆盖按键回落 properties 默认值。 */
    public String getEnum(final String fullKey) {
        final Object v = resolve(fullKey);
        if (v == REDIS_FAILURE) {
            return failSafeEnum(fullKey);
        }
        return v != null ? v.toString() : defaultEnum(fullKey);
    }

    /** 读原始对象（供自定义类型使用）。 */
    public Object get(final String fullKey) {
        final Object v = resolve(fullKey);
        return v == REDIS_FAILURE ? null : v;
    }

    // ========== 写入口（C0.2 端点调用） ==========

    /**
     * 写 A/B 类键。多副本部署写 A 类且集群事件未启用时抛
     * {@link IllegalStateException("CLUSTER_EVENTS_DISABLED")}，由 controller 转 409。
     */
    public void set(final String fullKey, final Object value) {
        final ConfigKey key = requireKey(fullKey);
        if (key.tier() == Tier.C) {
            throw new IllegalArgumentException("IMMUTABLE_AT_RUNTIME");
        }
        if (key.tier() == Tier.A) {
            setAKey(key, value);
        } else {
            overrides.put(fullKey, value);
        }
    }

    /** 清空运行时覆盖（回滚点）。 */
    public void clearOverrides() {
        overrides.clear();
        aCache.clear();
    }

    /** 当前是否多副本部署。 */
    public boolean isMultiReplica() {
        return multiReplica;
    }

    /** 当前是否启用集群事件。 */
    public boolean isClusterEventsEnabled() {
        return clusterEventsEnabled;
    }

    /** 查询键元信息（供 controller 构建 editable/reason）。 */
    public static ConfigKey keyOf(final String fullKey) {
        return SavingsConfigKeys.BY_FULL_KEY.get(fullKey);
    }

    // ========== 内部：读分流 ==========

    private Object resolve(final String fullKey) {
        final ConfigKey key = SavingsConfigKeys.BY_FULL_KEY.get(fullKey);
        final boolean isA = key != null && key.tier() == Tier.A;
        if (isA && multiReplica) {
            return resolveAMultiReplica(fullKey);
        }
        // 单副本 / 纯 OSS：A 与 B 都走本地 override。
        return overrides.get(fullKey);
    }

    private Object resolveAMultiReplica(final String fullKey) {
        final CacheEntry cached = aCache.get(fullKey);
        if (cached != null && !cached.expired()) {
            return cached.value();
        }
        final StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            log.warn("多副本 A 类键 {} Redis 不可用，回落 fail-safe", fullKey);
            return REDIS_FAILURE;
        }
        try {
            final String raw = redis.opsForValue().get(redisKey(fullKey));
            if (raw == null) {
                return null; // Redis 正常、键未覆盖 → 回落 yml 静态默认
            }
            aCache.put(fullKey, new CacheEntry(raw, System.currentTimeMillis()));
            return raw;
        } catch (final RuntimeException e) {
            log.warn("多副本 A 类键 {} 读取 Redis 失败，回落 fail-safe: {}", fullKey, e.toString());
            return REDIS_FAILURE;
        }
    }

    private void setAKey(final ConfigKey key, final Object value) {
        if (multiReplica) {
            if (!clusterEventsEnabled) {
                throw new IllegalStateException("CLUSTER_EVENTS_DISABLED");
            }
            final StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
            if (redis == null) {
                throw new IllegalStateException("REDIS_UNAVAILABLE");
            }
            try {
                redis.opsForValue().set(redisKey(key.fullKey()), String.valueOf(value));
            } catch (final RuntimeException e) {
                throw new IllegalStateException("REDIS_UNAVAILABLE", e);
            }
            aCache.put(key.fullKey(), new CacheEntry(String.valueOf(value), System.currentTimeMillis()));
        } else {
            // 单副本/纯 OSS：本地 override 立即生效
            overrides.put(key.fullKey(), value);
        }
    }

    private static String redisKey(final String fullKey) {
        return "savings:config:" + fullKey;
    }

    private static ConfigKey requireKey(final String fullKey) {
        final ConfigKey key = SavingsConfigKeys.BY_FULL_KEY.get(fullKey);
        if (key == null) {
            throw new IllegalArgumentException("UNKNOWN_KEY: " + fullKey);
        }
        return key;
    }

    private static boolean parseBool(final Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(v.toString());
    }

    // ========== 默认值 / fail-safe ==========

    /** Redis 故障时的 bool fail-safe：routing→false，price-guard→true，capability-floor→false。 */
    private boolean failSafeBool(final String fullKey) {
        if (SavingsConfigKeys.ROUTING_ENABLED.fullKey().equals(fullKey)) {
            return false; // 故障时停止换模型，保守
        }
        if (SavingsConfigKeys.FALLBACK_PRICE_GUARD_ENABLED.fullKey().equals(fullKey)) {
            return true; // 故障时守卫保持 fail-closed
        }
        if (SavingsConfigKeys.CAPABILITY_FLOOR_ENABLED.fullKey().equals(fullKey)) {
            // 显式覆盖（评审建议③）：故障时能力下限闸关闭=不拦截。安全性由
            // ROUTING_ENABLED fail-safe=false 兜底（总闸关 → S5 改写整体停止）。
            return false;
        }
        return false;
    }

    /** Redis 故障时的枚举 fail-safe：kill-switch→HUMAN_ONLY。 */
    private String failSafeEnum(final String fullKey) {
        if (SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey().equals(fullKey)) {
            return "HUMAN_ONLY";
        }
        return defaultEnum(fullKey);
    }

    private boolean defaultBool(final String fullKey) {
        if (SavingsConfigKeys.FALLBACK_PRICE_GUARD_ENABLED.fullKey().equals(fullKey)) {
            // yml 静态默认 false（T1.1 无感上线）；fail-safe 分支独立回 true（fail-closed）。
            return properties.isFallbackPriceGuardEnabled();
        }
        if (SavingsConfigKeys.ROUTING_ENABLED.fullKey().equals(fullKey)) {
            return properties.isRoutingEnabled(); // fail-safe=false
        }
        if (SavingsConfigKeys.CAPABILITY_FLOOR_ENABLED.fullKey().equals(fullKey)) {
            return properties.isCapabilityFloorEnabled(); // #47 A 类 yml 回落，默认 false
        }
        // 其他 bool 键：有覆盖值走覆盖，无覆盖回落 properties 字段（各任务卡按需扩展）
        return false;
    }

    private int defaultInt(final String fullKey) {
        if (SavingsConfigKeys.FALLBACK_MAX_ATTEMPTS.fullKey().equals(fullKey)) {
            return properties.getFallbackMaxFallbackAttempts();
        }
        if (SavingsConfigKeys.GUARD_MIN_PAYBACK_TURNS.fullKey().equals(fullKey)) {
            return properties.getGuardMinPaybackTurns();
        }
        if (SavingsConfigKeys.CREDIT_TTL_HOURS.fullKey().equals(fullKey)) {
            return properties.getCreditTtlHours();
        }
        if (SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey().equals(fullKey)) {
            return properties.getBudgetThresholdPercent();
        }
        if (SavingsConfigKeys.DEDUP_TTL_SECONDS.fullKey().equals(fullKey)) {
            return properties.getDedupTtlSeconds();
        }
        if (SavingsConfigKeys.LOOP_THRESHOLD.fullKey().equals(fullKey)) {
            return properties.getLoopThreshold();
        }
        if (SavingsConfigKeys.APPROVAL_AUTO_ESCALATE_HOURS.fullKey().equals(fullKey)) {
            return properties.getApprovalAutoEscalateHours();
        }
        if (SavingsConfigKeys.INPUT_COMPRESSION_KEEP_RECENT_TURNS.fullKey().equals(fullKey)) {
            return properties.getInputCompressionKeepRecentTurns();
        }
        if (SavingsConfigKeys.BATCH_MAX_ITEMS.fullKey().equals(fullKey)) {
            return properties.getBatchMaxItems();
        }
        return 0;
    }

    private BigDecimal defaultBigDecimal(final String fullKey) {
        if (SavingsConfigKeys.FALLBACK_MAX_COST_RATIO.fullKey().equals(fullKey)) {
            return properties.getFallbackMaxFallbackCostRatio();
        }
        if (SavingsConfigKeys.GUARD_MIN_SAVING_RATIO.fullKey().equals(fullKey)) {
            return properties.getGuardMinSavingRatio();
        }
        if (SavingsConfigKeys.GUARD_MAX_TOKEN_INFLATION.fullKey().equals(fullKey)) {
            return properties.getGuardMaxTokenInflation();
        }
        if (SavingsConfigKeys.APPROVAL_THRESHOLD_RATIO.fullKey().equals(fullKey)) {
            return properties.getApprovalThresholdRatio();
        }
        if (SavingsConfigKeys.CHARGEBACK_MARKUP_RATIO.fullKey().equals(fullKey)) {
            return properties.getChargebackMarkupRatio();
        }
        if (SavingsConfigKeys.COST_PREFLIGHT_THRESHOLD_RATIO.fullKey().equals(fullKey)) {
            return properties.getCostPreflightThresholdRatio();
        }
        return BigDecimal.ZERO;
    }

    private double defaultDouble(final String fullKey) {
        if (SavingsConfigKeys.CACHE_SEMANTIC_THRESHOLD_HIGH.fullKey().equals(fullKey)) {
            return properties.getCacheSemanticThresholdHigh();
        }
        if (SavingsConfigKeys.CACHE_SEMANTIC_THRESHOLD_LOW.fullKey().equals(fullKey)) {
            return properties.getCacheSemanticThresholdLow();
        }
        if (SavingsConfigKeys.SESSION_BOUNDARY_CACHE_HOT_THRESHOLD.fullKey().equals(fullKey)) {
            return properties.getSessionBoundaryCacheHotThreshold();
        }
        if (SavingsConfigKeys.COST_PREFLIGHT_THRESHOLD_RATIO.fullKey().equals(fullKey)) {
            return properties.getCostPreflightThresholdRatio().doubleValue();
        }
        return 0d;
    }

    private String defaultEnum(final String fullKey) {
        if (SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey().equals(fullKey)) {
            // 运行时完全读不到时 fail-safe = HUMAN_ONLY（不静默当 LIVE）
            final String configured = properties.getKillSwitchFeature();
            return configured != null && !configured.isBlank() ? configured : "HUMAN_ONLY";
        }
        if (SavingsConfigKeys.CLASSIFIER.fullKey().equals(fullKey)) {
            return properties.getClassifier();
        }
        if (SavingsConfigKeys.ANOMALY_MODE.fullKey().equals(fullKey)) {
            return properties.getAnomalyMode();
        }
        if (SavingsConfigKeys.WHITELIST_MODE.fullKey().equals(fullKey)) {
            return properties.getWhitelistMode();
        }
        if (SavingsConfigKeys.BILL_PRICE_TABLE_VERSION.fullKey().equals(fullKey)) {
            return properties.getBillPriceTableVersion();
        }
        return "";
    }

    /** A 类本地缓存条目。 */
    private record CacheEntry(String value, long writtenAt) {
        boolean expired() {
            return System.currentTimeMillis() - writtenAt >= A_CACHE_TTL_MS;
        }
    }
}
