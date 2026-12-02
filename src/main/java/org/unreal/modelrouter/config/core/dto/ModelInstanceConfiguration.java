package org.unreal.modelrouter.config.core.dto;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 模型实例配置 DTO
 * 充血模型：包含与 Map 的互相转换能力
 */
public record ModelInstanceConfiguration(
        String name,
        String baseUrl,
        String path,
        String adapter,
        Integer weight,
        String status,
        RateLimitConfiguration rateLimit,
        CircuitBreakerConfiguration circuitBreaker,
        FallbackConfiguration fallback,
        Map<String, String> headers,
        Map<String, String> tags,
        String instanceId
) {
    /**
     * 创建默认实例配置
     */
    public static ModelInstanceConfiguration defaultConfig(final String name, final String baseUrl) {
        return new ModelInstanceConfiguration(
                name,
                baseUrl,
                "/v1/chat/completions",
                null,
                1,
                "active",
                RateLimitConfiguration.defaultConfig(),
                CircuitBreakerConfiguration.defaultConfig(),
                FallbackConfiguration.defaultConfig(),
                Map.of(),
                Map.of(),
                null
        );
    }

    /**
     * 检查实例是否活跃
     */
    public boolean isActive() {
        return isActiveStatus(status);
    }

    /**
     * 实例启用状态的统一判定（F5 状态口径分裂修复）。
     *
     * <p>历史上管理面接受 {@code ENABLED/enabled} 并原样落库（{@code ServiceInstanceManager:342}
     * 的 {@code toUpperCase()}），而路由侧只认 {@code active}，导致按管理语义建的实例被静默过滤、
     * 只报「Pool has no available members」。此处统一：{@code null}（默认）、{@code active}、
     * {@code enabled} 三者（大小写不敏感）均视为启用；其余（inactive/error/disabled）视为停用。
     * 所有运行时过滤点（SelectInstanceOptimizer / ServiceInstanceSelector / AdapterTracingManager）
     * 共用本方法，避免口径再次漂移。</p>
     *
     * @param status 实例状态字符串，可为 null
     * @return true 表示启用
     */
    public static boolean isActiveStatus(final String status) {
        if (status == null) {
            return true;
        }
        final String normalized = status.trim().toLowerCase();
        return normalized.isEmpty() || "active".equals(normalized) || "enabled".equals(normalized);
    }

    /**
     * 从 Map 转换为 DTO
     */
    @SuppressWarnings("unchecked")
    public static ModelInstanceConfiguration fromMap(final Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        return new ModelInstanceConfiguration(
                getString(map, "name"),
                getString(map, "baseUrl"),
                getString(map, "path"),
                getString(map, "adapter"),
                getInteger(map, "weight"),
                getString(map, "status"),
                RateLimitConfiguration.fromMap(getMap(map, "rateLimit")),
                CircuitBreakerConfiguration.fromMap(getMap(map, "circuitBreaker")),
                FallbackConfiguration.fromMap(getMap(map, "fallback")),
                getStringMap(map, "headers"),
                getStringMap(map, "tags"),
                getString(map, "instanceId")
        );
    }

    /**
     * 转换为 Map
     */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        if (name != null) {
            map.put("name", name);
        }
        if (baseUrl != null) {
            map.put("baseUrl", baseUrl);
        }
        if (path != null) {
            map.put("path", path);
        }
        if (adapter != null) {
            map.put("adapter", adapter);
        }
        if (weight != null) {
            map.put("weight", weight);
        }
        if (status != null) {
            map.put("status", status);
        }
        if (rateLimit != null) {
            map.put("rateLimit", rateLimit.toMap());
        }
        if (circuitBreaker != null) {
            map.put("circuitBreaker", circuitBreaker.toMap());
        }
        if (fallback != null) {
            map.put("fallback", fallback.toMap());
        }
        if (headers != null) {
            map.put("headers", headers);
        }
        if (tags != null) {
            map.put("tags", tags);
        }
        if (instanceId != null) {
            map.put("instanceId", instanceId);
        }
        return map;
    }

    /**
     * 从 Map 列表转换为 DTO 列表
     */
    @SuppressWarnings("unchecked")
    public static List<ModelInstanceConfiguration> fromMapList(final List<Map<String, Object>> maps) {
        if (maps == null) {
            return new ArrayList<>();
        }
        return maps.stream()
                .map(ModelInstanceConfiguration::fromMap)
                .collect(Collectors.toList());
    }

    /**
     * 转换为 Map 列表
     */
    public static List<Map<String, Object>> toMapList(final List<ModelInstanceConfiguration> instances) {
        if (instances == null) {
            return new ArrayList<>();
        }
        return instances.stream()
                .map(ModelInstanceConfiguration::toMap)
                .collect(Collectors.toList());
    }

    private static String getString(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        return value instanceof String ? (String) value : null;
    }

    private static Integer getInteger(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        return value instanceof Number ? ((Number) value).intValue() : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> getMap(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> getStringMap(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        if (value instanceof Map) {
            Map<String, Object> rawMap = (Map<String, Object>) value;
            Map<String, String> result = new HashMap<>();
            for (Map.Entry<String, Object> entry : rawMap.entrySet()) {
                if (entry.getValue() instanceof String) {
                    result.put(entry.getKey(), (String) entry.getValue());
                }
            }
            return result;
        }
        return Map.of();
    }
}
