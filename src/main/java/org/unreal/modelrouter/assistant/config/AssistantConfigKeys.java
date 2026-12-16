/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * AI 助手配置键常量集合（《Trunkline 嵌入式 AI 能力 — 系统复杂度治理方案》§7）。
 *
 * <p><b>9 键全部登记为 A 类热改</b>：改后即时生效、无需重启；走 Redis 事实源 +
 * {@code SavingsConfigChangeBus} 广播。assistant 域是独立域，<b>不进</b>
 * {@code SavingsConfigKeys}（那是节降域专用登记表）。</p>
 *
 * <p><b>安全边界</b>：全部 9 键在 {@code AssistantGuardrail} 的 L3 禁区集合中——
 * AI 只能解释、永远不能生成写请求（自我提权防线，方案 §6.1）。</p>
 *
 * @author Trunkline Team
 */
public final class AssistantConfigKeys {

    /** 配置键统一前缀。 */
    public static final String PREFIX = "trunkline.assistant.";

    /** AI 助手总闸；默认 false，关=业务端点 404（元端点 status/events 仍可用）。 */
    public static final ConfigKey ENABLED = key("enabled", "false");
    /** 生成/问答使用的模型（网关路由名）；留空按形态降级（企业价表选模 / OSS 用 fallback-model）。 */
    public static final ConfigKey GENERATOR_MODEL = key("generator-model", "");
    /** fail-soft 兜底模型（OSS 留空时的固定模型来源）。 */
    public static final ConfigKey FALLBACK_MODEL = key("fallback-model", "default-chat");
    /** 每管理员每分钟 AI 任务上限（Redis 滑动窗口；无 Redis 退本地计数）。 */
    public static final ConfigKey RATE_LIMIT_PER_MIN = key("rate-limit-per-min", "10");
    /** 生成类单次输出上限。 */
    public static final ConfigKey MAX_OUTPUT_TOKENS = key("max-output-tokens", "2000");
    /** 问答类单次输出上限。 */
    public static final ConfigKey QA_MAX_OUTPUT_TOKENS = key("qa-max-output-tokens", "1000");
    /** LLM 调用超时（秒），超时即降级。 */
    public static final ConfigKey TIMEOUT_SECONDS = key("timeout-seconds", "30");
    /** 自家网关 loopback 地址；不硬编码 8080。 */
    public static final ConfigKey LOOPBACK_URL = key("loopback-url", "http://127.0.0.1:${server.port:8080}");
    /** 语义检索的 embedding 模型；留空=不启用，降级为锚点+字面检索。 */
    public static final ConfigKey EMBEDDING_MODEL = key("embedding-model", "");

    /** 全部 9 键（顺序与方案 §7 表格一致）。 */
    public static final List<ConfigKey> ALL = List.of(
            ENABLED, GENERATOR_MODEL, FALLBACK_MODEL, RATE_LIMIT_PER_MIN,
            MAX_OUTPUT_TOKENS, QA_MAX_OUTPUT_TOKENS, TIMEOUT_SECONDS,
            LOOPBACK_URL, EMBEDDING_MODEL);

    /** 完整键（含前缀）→ 元信息索引。 */
    public static final Map<String, ConfigKey> BY_FULL_KEY = ALL.stream()
            .collect(Collectors.toUnmodifiableMap(ConfigKey::fullKey, k -> k, (a, b) -> a));

    private AssistantConfigKeys() {
    }

    private static ConfigKey key(final String relative, final String defaultValue) {
        return new ConfigKey(PREFIX + relative, defaultValue);
    }

    /** 一个配置键的元信息（assistant 域全部 A 类热改，无需 tier 字段）。 */
    public record ConfigKey(String fullKey, String defaultValue) {
        public ConfigKey {
            Objects.requireNonNull(fullKey);
            Objects.requireNonNull(defaultValue);
        }
    }
}
