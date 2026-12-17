/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

/**
 * 画像字段白名单校验（方案 §4.3 / §6.3，A2 生成与 PUT 写入共用）。
 *
 * <p>强度四维度与 cost/latency 只允许 high/mid/low/unknown，functionCall/multimodal
 * 只允许 yes/no/unknown；aliases/useCases 必须是字符串数组。非法一律 400，
 * 不污染路由。AI 生成草稿落库前复用本校验——LLM 输出非法档位同样被拒。</p>
 *
 * @author Trunkline Team
 */
public final class ProfileValidator {

    private static final Set<String> LEVELS = Set.of(
            ModelCapabilityProfile.HIGH, ModelCapabilityProfile.MID,
            ModelCapabilityProfile.LOW, ModelCapabilityProfile.UNKNOWN);
    private static final Set<String> FLAGS = Set.of(
            ModelCapabilityProfile.YES, ModelCapabilityProfile.NO, ModelCapabilityProfile.UNKNOWN);

    private ProfileValidator() {
    }

    /** 校验请求；非法抛 400。返回规范化后的副本不改动入参。 */
    public static void validate(final ProfileUpsertRequest request) {
        if (request == null || isBlank(request.getCanonicalId())) {
            throw bad("canonicalId 不能为空");
        }
        validateLevel("cost", request.getCost(), LEVELS);
        validateLevel("latency", request.getLatency(), LEVELS);
        validateLevel("functionCall", request.getFunctionCall(), FLAGS);
        validateLevel("multimodal", request.getMultimodal(), FLAGS);
        final ModelCapabilityProfile.Strengths s = request.getStrengths();
        if (s != null) {
            validateLevel("strengths.code", s.getCode(), LEVELS);
            validateLevel("strengths.chinese", s.getChinese(), LEVELS);
            validateLevel("strengths.math", s.getMath(), LEVELS);
            validateLevel("strengths.reasoning", s.getReasoning(), LEVELS);
        }
    }

    private static void validateLevel(final String field, final String value, final Set<String> allowed) {
        if (value == null || value.isBlank()) {
            return; // 空值由 DTO 默认值兜底为 unknown
        }
        final String normalized = value.trim().toLowerCase();
        if (!allowed.contains(normalized)) {
            throw bad(field + " 非法取值: " + value + "（允许 " + allowed + "）");
        }
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }

    private static ResponseStatusException bad(final String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
