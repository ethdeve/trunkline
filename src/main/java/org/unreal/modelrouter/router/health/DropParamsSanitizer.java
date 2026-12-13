/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.health;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 降级切换时的非标参数清洗器（G9，T2.5）.
 *
 * <p>降级到不同厂商实例时，上游可能不认识原请求的某些非标参数（如 Anthropic 的
 * {@code top_k} 落到只认 OpenAI 子集的下游），导致 400 二次失败。本组件做两件纯函数事：</p>
 * <ol>
 *   <li>{@link #nonStandardParams(Map)} 从 wireMessages 之外的顶层扩展参数里识别非标键；</li>
 *   <li>{@link #sanitizedBody(Map)} 产出清洗后的请求体：移除已知非标键，并注入
 *       {@code drop_params=true}（厂商支持时由 transformer 合并到最终 body）。</li>
 * </ol>
 *
 * <p><b>零侵入</b>：本类不改 DTO/transformer，只提供纯函数结果；是否在降级路径注入由
 * C 类开关 {@code health-first.drop-params.enabled} 决定，调用方读取后决定合并。
 * 关闭时调用方不调用本组件，行为与改前逐字节一致。</p>
 *
 * @author Trunkline Team
 */
@Component
public class DropParamsSanitizer {

    /** 降级时优先丢弃的非标参数键（各厂商方言，目标端通常不支持）。 */
    private static final Set<String> NON_STANDARD_KEYS = Set.of(
            "top_k", "repetition_penalty", "min_p", "use_beam_search",
            "add_generation_prompt", "return_token_ids", "cache_salt");

    /** drop_params 标记键。 */
    public static final String DROP_PARAMS_KEY = "drop_params";

    /**
     * 识别请求体中的非标参数键（只读，不改入参）。
     *
     * @param body 请求体 map（可为 null）
     * @return 命中的非标键（有序）
     */
    public List<String> nonStandardParams(final Map<String, Object> body) {
        final Set<String> found = new LinkedHashSet<>();
        if (body == null) {
            return List.of();
        }
        for (final String key : NON_STANDARD_KEYS) {
            if (body.containsKey(key)) {
                found.add(key);
            }
        }
        return new ArrayList<>(found);
    }

    /**
     * 产出清洗后的请求体副本：移除非标键 + 注入 drop_params=true.
     *
     * @param body 原请求体（不被修改）
     * @return 清洗后的新 map；body 为 null 时返回仅含 drop_params 的 map
     */
    public Map<String, Object> sanitizedBody(final Map<String, Object> body) {
        final Map<String, Object> cleaned = new java.util.LinkedHashMap<>();
        if (body != null) {
            body.forEach((k, v) -> {
                if (!NON_STANDARD_KEYS.contains(k)) {
                    cleaned.put(k, v);
                }
            });
        }
        cleaned.put(DROP_PARAMS_KEY, Boolean.TRUE);
        return cleaned;
    }
}
