/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.config.core.dto;

import java.util.HashMap;
import java.util.Map;

/**
 * 会话粘性配置 DTO（上游 #1095 / #1099 对齐，本仓口径按 v1.5 拍板调整）。
 *
 * <p>对应配置面里的 {@code sticky} 块：
 *
 * <pre>{@code
 * sticky:
 *   enabled: false
 *   affinityKeyScope: tenant_model
 * }</pre>
 *
 * <p><b>本仓与上游的关键差异（默认开启不动）：</b>上游 defaultConfig() 返回
 * {@code enabled=false}，本仓服务端缺省是「多实例时粘性 tenant_model 开启」
 * （见 {@code ModelServiceRegistry.getStickyScope}）。为避免「未配置」与
 * 「显式开启/关闭」混淆，{@link #defaultConfig()} 返回 {@code null}
 * 表示「未配置过」——此时 {@link #toMap()} 不输出 sticky 键，
 * GET 回读不携带该键，前端按服务端缺省展示「开启」。</p>
 *
 * <p>无法识别的 {@code enabled}（既不是布尔也不是 "true"/"false" 字符串）按
 * {@code null} 处理 —— 调用方据此回落到默认值，而不是误把它当成「已关闭」。
 * 这一点上游与本地一致：{@code getStickyScope} 把非 TRUE 一律当关闭，
 * 写坏字段绝不能变成显式关。</p>
 *
 * @author Trunkline Team
 */
public record StickyConfiguration(
        Boolean enabled,
        String affinityKeyScope
) {
    /** 未配置：不输出 sticky 键，运行时按服务端缺省（tenant_model 开启）执行。 */
    public static StickyConfiguration defaultConfig() {
        return null;
    }

    /** 从 Map 转换；map 为 null 时返回 null（未配置）。 */
    public static StickyConfiguration fromMap(final Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        return new StickyConfiguration(getBoolean(map, "enabled"), getString(map, "affinityKeyScope"));
    }

    /** 只输出非 null 字段，避免往配置树写 {@code enabled: null} 误关粘性。 */
    public Map<String, Object> toMap() {
        final Map<String, Object> map = new HashMap<>();
        if (enabled != null) {
            map.put("enabled", enabled);
        }
        if (affinityKeyScope != null) {
            map.put("affinityKeyScope", affinityKeyScope);
        }
        return map;
    }

    private static String getString(final Map<String, Object> map, final String key) {
        final Object value = map.get(key);
        return value instanceof String ? (String) value : null;
    }

    private static Boolean getBoolean(final Map<String, Object> map, final String key) {
        final Object value = map.get(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof String) {
            final String text = ((String) value).trim();
            if ("true".equalsIgnoreCase(text)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text)) {
                return Boolean.FALSE;
            }
        }
        // 写坏字段不写成 false：getStickyScope 把非 TRUE 一律当关闭，写 false 会误关粘性
        return null;
    }
}
