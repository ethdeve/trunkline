package org.unreal.modelrouter.savings.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 节降成本配置键常量集合（《节降成本·开发落地方案》C0.4）。
 *
 * <p><b>46 键清单为唯一依据</b>：基线 24 + 落地新增 13 + 简写补全 9 = 46，
 * 减去 v1.7 撤销的 #14 {@code governance.org-quota.inherit} = 45，
 * 再加 #47 {@code capability-floor.enabled} = 有效 46。
 * 前端配置页与后端 validate 均从此类取键，禁止字符串字面量散落。</p>
 *
 * <p>#19 {@code output.max-tokens-by-task.{task}} 与 #46 {@code anomaly.whitelist.*}
 * 是键族模板：常量按模板登记各一条，运行时由 task 名 / 白名单条目动态拼接；
 * 单测对模板键断言存在即可，不逐一硬编码。</p>
 *
 * @author Trunkline Team
 */
public final class SavingsConfigKeys {

    /** 配置键统一前缀。 */
    public static final String PREFIX = "trunkline.savings.";

    // ===== A 类（4 键，运行时热改；多副本以 Redis 为事实源） =====
    /** #7 降级链价格守卫开关。 */
    public static final ConfigKey FALLBACK_PRICE_GUARD_ENABLED = key("fallback.price-guard.enabled", Tier.A, false);
    /** #13 功能级 kill switch。 */
    public static final ConfigKey KILL_SWITCH_FEATURE = key("governance.kill-switch.feature", Tier.A, false);
    /** #24 全局路由总闸。 */
    public static final ConfigKey ROUTING_ENABLED = key("routing.enabled", Tier.A, false);
    /** #47 能力下限总闸（S1 能力下限 + S5 目标校验；A 类热改）。 */
    public static final ConfigKey CAPABILITY_FLOOR_ENABLED = key("capability-floor.enabled", Tier.A, false);

    // ===== B 类（运营参数，热改；重启回落 DB 基线，无基线回落 yml） =====
    /** #2 语义缓存高阈值。 */
    public static final ConfigKey CACHE_SEMANTIC_THRESHOLD_HIGH = key("cache.semantic.threshold-high", Tier.B, false);
    /** #3 语义缓存低阈值。 */
    public static final ConfigKey CACHE_SEMANTIC_THRESHOLD_LOW = key("cache.semantic.threshold-low", Tier.B, false);
    /** #5 降级链最大尝试次数。 */
    public static final ConfigKey FALLBACK_MAX_ATTEMPTS = key("fallback.max-fallback-attempts", Tier.B, false);
    /** #6 降级链最大成本比。 */
    public static final ConfigKey FALLBACK_MAX_COST_RATIO = key("fallback.max-fallback-cost-ratio", Tier.B, true);
    /** #9 异常检测模式。 */
    public static final ConfigKey ANOMALY_MODE = key("governance.anomaly.mode", Tier.B, false);
    /** #10 审批阈值比例。 */
    public static final ConfigKey APPROVAL_THRESHOLD_RATIO = key("governance.approval.threshold-ratio", Tier.B, false);
    /** #12 额度 TTL 小时。 */
    public static final ConfigKey CREDIT_TTL_HOURS = key("governance.credit.ttl-hours", Tier.B, false);
    /** #16 token 膨胀上限（步骤二启用：待 DecisionContext 接入换后实测 token，
     *  按 actualTokens/baselineTokens-1 接线；步骤一规则层不消费本键）。 */
    public static final ConfigKey GUARD_MAX_TOKEN_INFLATION = key("guard.max-token-inflation", Tier.B, true);
    /** #17 最小回本轮数。 */
    public static final ConfigKey GUARD_MIN_PAYBACK_TURNS = key("guard.min-payback-turns", Tier.B, true);
    /** #18 最小节省比例。 */
    public static final ConfigKey GUARD_MIN_SAVING_RATIO = key("guard.min-saving-ratio", Tier.B, true);
    /** #25 batch 单批上限。 */
    public static final ConfigKey BATCH_MAX_ITEMS = key("governance.batch.max-items", Tier.B, false);
    /** #27 预算告警阈值百分比。 */
    public static final ConfigKey BUDGET_THRESHOLD_PERCENT = key("governance.budget.threshold-percent", Tier.B, false);
    /** #28 chargeback markup 比例。 */
    public static final ConfigKey CHARGEBACK_MARKUP_RATIO = key("governance.chargeback.markup-ratio", Tier.B, true);
    /** #37 whitelist 模式。 */
    public static final ConfigKey WHITELIST_MODE = key("governance.whitelist.mode", Tier.B, false);
    /** #38 去重 TTL 秒。 */
    public static final ConfigKey DEDUP_TTL_SECONDS = key("governance.dedup-ttl-seconds", Tier.B, false);
    /** #39 环路阈值。 */
    public static final ConfigKey LOOP_THRESHOLD = key("governance.loop-threshold", Tier.B, false);
    /** #40 成本预检阈值比例。 */
    public static final ConfigKey COST_PREFLIGHT_THRESHOLD_RATIO =
            key("governance.cost-preflight.threshold-ratio", Tier.B, false);
    /** #41 审批自动升级小时。 */
    public static final ConfigKey APPROVAL_AUTO_ESCALATE_HOURS =
            key("governance.approval.auto-escalate-hours", Tier.B, false);
    /** #42 输入压缩保留轮数。 */
    public static final ConfigKey INPUT_COMPRESSION_KEEP_RECENT_TURNS =
            key("governance.input-compression.keep-recent-turns", Tier.B, false);
    /** #43 会话边界缓存热度阈值。 */
    public static final ConfigKey SESSION_BOUNDARY_CACHE_HOT_THRESHOLD =
            key("governance.session-boundary.cache-hot-threshold", Tier.B, false);
    /** #46 异常白名单键族。 */
    public static final ConfigKey ANOMALY_WHITELIST = key("governance.anomaly.whitelist.*", Tier.B, false);

    // ===== C 类（冷生效，重启；只能注入 SavingsProperties 读） =====
    /** #1 语义缓存开关。 */
    public static final ConfigKey CACHE_SEMANTIC_ENABLED = key("cache.semantic.enabled", Tier.C, false);
    /** #4 分类器实现。 */
    public static final ConfigKey CLASSIFIER = key("classifier", Tier.C, false);
    /** #8 异常检测开关。 */
    public static final ConfigKey ANOMALY_DETECTION_ENABLED =
            key("governance.anomaly-detection.enabled", Tier.C, false);
    /** #11 成本预检开关。 */
    public static final ConfigKey COST_PREFLIGHT_ENABLED = key("governance.cost-preflight.enabled", Tier.C, false);
    /** #15 任务归因开关。 */
    public static final ConfigKey TASK_ATTRIBUTION_ENABLED = key("governance.task-attribution.enabled", Tier.C, false);
    /** #19 按任务 max_tokens 键族。 */
    public static final ConfigKey MAX_TOKENS_BY_TASK = key("output.max-tokens-by-task.{task}", Tier.C, false);
    /** #20 按任务 max_tokens 总开关。 */
    public static final ConfigKey MAX_TOKENS_BY_TASK_ENABLED = key("output.max-tokens-by-task.enabled", Tier.C, false);
    /** #21 schema 校验开关。 */
    public static final ConfigKey SCHEMA_VALIDATION_ENABLED = key("output.schema-validation.enabled", Tier.C, false);
    /** #22 prompt cache 开关。 */
    public static final ConfigKey PROMPT_CACHE_ENABLED = key("prompt-cache.enabled", Tier.C, false);
    /** #23 厂商价格路由开关。 */
    public static final ConfigKey PROVIDER_PRICE_ROUTING_ENABLED = key("provider-price-routing.enabled", Tier.C, false);
    /** #26 账单价格表版本。 */
    public static final ConfigKey BILL_PRICE_TABLE_VERSION = key("governance.bill.price-table-version", Tier.C, false);
    /** #29 降级透明通知开关。 */
    public static final ConfigKey DOWNGRADE_NOTICE_ENABLED = key("governance.downgrade-notice.enabled", Tier.C, false);
    /** #30 健康优先开关。 */
    public static final ConfigKey HEALTH_FIRST_ENABLED = key("governance.health-first.enabled", Tier.C, false);
    /** #31 在途去重开关。 */
    public static final ConfigKey INFLIGHT_DEDUP_ENABLED = key("governance.inflight-dedup.enabled", Tier.C, false);
    /** #32 输入压缩开关。 */
    public static final ConfigKey INPUT_COMPRESSION_ENABLED =
            key("governance.input-compression.enabled", Tier.C, false);
    /** #33 价格标签开关。 */
    public static final ConfigKey PRICE_TAG_ENABLED = key("governance.price-tag.enabled", Tier.C, true);
    /** #34 节省归因开关。 */
    public static final ConfigKey SAVING_ATTRIBUTION_ENABLED =
            key("governance.saving-attribution.enabled", Tier.C, false);
    /** #35 会话边界开关。 */
    public static final ConfigKey SESSION_BOUNDARY_ENABLED = key("governance.session-boundary.enabled", Tier.C, false);
    /** #36 showback 开关。 */
    public static final ConfigKey SHOWBACK_ENABLED = key("governance.showback.enabled", Tier.C, false);
    /** #44 健康优先参数清洗开关。 */
    public static final ConfigKey HEALTH_FIRST_DROP_PARAMS_ENABLED =
            key("governance.health-first.drop-params.enabled", Tier.C, false);
    /** #45 batch 总开关。 */
    public static final ConfigKey BATCH_ENABLED = key("governance.batch.enabled", Tier.C, false);

    /** 全部 46 键（顺序与清单一致；#14 已撤销不在此列）。 */
    public static final List<ConfigKey> ALL = List.of(
            // A 类 4
            FALLBACK_PRICE_GUARD_ENABLED, KILL_SWITCH_FEATURE, ROUTING_ENABLED, CAPABILITY_FLOOR_ENABLED,
            // B 类 21
            CACHE_SEMANTIC_THRESHOLD_HIGH, CACHE_SEMANTIC_THRESHOLD_LOW,
            FALLBACK_MAX_ATTEMPTS, FALLBACK_MAX_COST_RATIO, ANOMALY_MODE,
            APPROVAL_THRESHOLD_RATIO, CREDIT_TTL_HOURS,
            GUARD_MAX_TOKEN_INFLATION, GUARD_MIN_PAYBACK_TURNS, GUARD_MIN_SAVING_RATIO,
            BATCH_MAX_ITEMS, BUDGET_THRESHOLD_PERCENT, CHARGEBACK_MARKUP_RATIO,
            WHITELIST_MODE, DEDUP_TTL_SECONDS, LOOP_THRESHOLD,
            COST_PREFLIGHT_THRESHOLD_RATIO, APPROVAL_AUTO_ESCALATE_HOURS,
            INPUT_COMPRESSION_KEEP_RECENT_TURNS, SESSION_BOUNDARY_CACHE_HOT_THRESHOLD,
            ANOMALY_WHITELIST,
            // C 类 21
            CACHE_SEMANTIC_ENABLED, CLASSIFIER, ANOMALY_DETECTION_ENABLED,
            COST_PREFLIGHT_ENABLED, TASK_ATTRIBUTION_ENABLED, MAX_TOKENS_BY_TASK,
            MAX_TOKENS_BY_TASK_ENABLED, SCHEMA_VALIDATION_ENABLED, PROMPT_CACHE_ENABLED,
            PROVIDER_PRICE_ROUTING_ENABLED, BILL_PRICE_TABLE_VERSION,
            DOWNGRADE_NOTICE_ENABLED, HEALTH_FIRST_ENABLED, INFLIGHT_DEDUP_ENABLED,
            INPUT_COMPRESSION_ENABLED, PRICE_TAG_ENABLED, SAVING_ATTRIBUTION_ENABLED,
            SESSION_BOUNDARY_ENABLED, SHOWBACK_ENABLED,
            HEALTH_FIRST_DROP_PARAMS_ENABLED, BATCH_ENABLED);

    /** 完整键（含前缀）→ ConfigKey 索引。 */
    public static final Map<String, ConfigKey> BY_FULL_KEY = ALL.stream()
            .collect(java.util.stream.Collectors.toUnmodifiableMap(
                    ConfigKey::fullKey, k -> k, (a, b) -> a));

    /** 运行时热改键集合（A + B）。 */
    public static final List<ConfigKey> RUNTIME_TIERS = ALL.stream()
            .filter(k -> k.tier() != Tier.C)
            .toList();

    private SavingsConfigKeys() {
    }

    private static ConfigKey key(final String relative, final Tier tier, final boolean needsPricing) {
        return new ConfigKey(PREFIX + relative, tier, needsPricing);
    }

    /** 分层：A 逃生闸 / B 运营参数 / C 冷生效。 */
    public enum Tier {
        A, B, C
    }

    /**
     * 一个配置键的元信息。
     *
     * @param fullKey       完整键（含 {@link #PREFIX}）
     * @param tier          分层
     * @param needsPricing  是否需要定价上下文（Y 键在无价时 B 类写入应被拒）
     */
    public record ConfigKey(String fullKey, Tier tier, boolean needsPricing) {
        public ConfigKey {
            Objects.requireNonNull(fullKey);
            Objects.requireNonNull(tier);
        }
    }
}
