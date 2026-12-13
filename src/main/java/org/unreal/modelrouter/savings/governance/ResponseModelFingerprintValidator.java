/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;

/**
 * G6 响应模型指纹校验（T2.1）.
 *
 * <p>流式与非流式均提取响应 {@code model} 字段，与请求声明的 model 比对：
 * 不一致产 {@code MODEL_FINGERPRINT_MISMATCH} 审计，<b>只观测不拦截</b>。</p>
 *
 * <p><b>合法改写豁免</b>：网关池名路由会把请求 model 改写为目标实例名
 * （见 {@code TokenUsageExtractor.GATEWAY_MODEL_REWRITE_ATTRIBUTE}），此时响应 model
 * 与<u>改写前</u>的请求声明必然不同——若改写凭据存在（rewriteTarget 非空）则跳过比对，
 * 避免正常池路由误报。调用方须在同步段捕获改写凭据并透传。</p>
 *
 * <p><b>无信号不误报</b>：请求声明或响应 model 任一为空/unknown、相等的别名形态
 * （忽略大小写与尾部日期快照后缀）均视为一致，不产审计。</p>
 *
 * <p><b>审计偏离</b>：{@code MODEL_FINGERPRINT_MISMATCH} 不在 31 项可落库枚举，
 * 复用 {@code SYSTEM_MAINTENANCE} + action 标注（同 C0/T1.1 策略，不动哈希链）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class ResponseModelFingerprintValidator {

    /** 模型指纹不一致审计动作标注。 */
    public static final String ACTION = AnomalyActionRouter.ACTION_MODEL_FINGERPRINT_MISMATCH;

    private static final String UNKNOWN = "unknown";

    private final ObjectProvider<SecurityAuditService> auditProvider;

    public ResponseModelFingerprintValidator(final ObjectProvider<SecurityAuditService> auditProvider) {
        this.auditProvider = auditProvider;
    }

    /**
     * 校验响应 JSON 的 model 字段与请求声明是否一致（不一致则审计）.
     *
     * @param jsonNode         下游响应 JSON（可为 null）
     * @param declaredModel    请求声明 model（改写前）
     * @param gatewayRewriteTarget 网关池名改写目标（非空表示合法改写，跳过校验）
     * @param tenantId         租户标识（审计标签；可为 null）
     */
    public void validate(final JsonNode jsonNode, final String declaredModel,
                         final String gatewayRewriteTarget, final String tenantId) {
        if (jsonNode == null || jsonNode.isMissingNode() || !jsonNode.has("model")) {
            return;
        }
        if (gatewayRewriteTarget != null && !gatewayRewriteTarget.isBlank()) {
            return; // 合法池名改写，跳过
        }
        final String responseModel = jsonNode.get("model").asText(null);
        if (inconsistent(declaredModel, responseModel)) {
            auditMismatch(declaredModel, responseModel, tenantId);
        }
    }

    /**
     * 流式链路专用：直接以响应 model 字符串比对（流式落库点只有 modelRef 无原始 JSON）.
     *
     * @param responseModel 响应 model（流式 modelRef）
     * @param declaredModel 请求声明 model（改写前）
     * @param gatewayRewriteTarget 网关池名改写目标（非空豁免）
     * @param tenantId 租户标识
     */
    public void validateModel(final String responseModel, final String declaredModel,
                              final String gatewayRewriteTarget, final String tenantId) {
        if (gatewayRewriteTarget != null && !gatewayRewriteTarget.isBlank()) {
            return;
        }
        if (inconsistent(declaredModel, responseModel)) {
            auditMismatch(declaredModel, responseModel, tenantId);
        }
    }

    /** 纯判定：声明与响应 model 是否不一致（公开供单测）。 */
    public static boolean inconsistent(final String declaredModel, final String responseModel) {
        if (blank(declaredModel) || blank(responseModel)) {
            return false;
        }
        final String a = normalize(declaredModel);
        final String b = normalize(responseModel);
        if (a.isEmpty() || b.isEmpty() || UNKNOWN.equals(a) || UNKNOWN.equals(b)) {
            return false;
        }
        return !a.equals(b);
    }

    /** 归一：trim + 小写 + 剥尾部日期快照后缀（避免 gpt-4o 与 gpt-4o-2024-11-20 误报）。 */
    private static String normalize(final String model) {
        final String trimmed = model.trim().toLowerCase(java.util.Locale.ROOT);
        return trimmed.replaceAll("-\\d{4}-\\d{2}-\\d{2}$|-\\d{8}$", "");
    }

    private static boolean blank(final String text) {
        return text == null || text.isBlank();
    }

    private void auditMismatch(final String declared, final String response, final String tenantId) {
        try {
            final SecurityAuditService audit = auditProvider != null
                    ? auditProvider.getIfAvailable() : null;
            if (audit == null) {
                return;
            }
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(ACTION)
                    .resource("model-fingerprint")
                    .details("MODEL_FINGERPRINT_MISMATCH declared=" + declared + " response=" + response
                            + " tenant=" + tenantId + "（响应 model 与请求声明不一致，仅审计不拦截）")
                    .success(true)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> log.info("G6 模型指纹不一致已审计: declared={} response={}", declared, response),
                    e -> log.warn("MODEL_FINGERPRINT_MISMATCH 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.warn("发送 MODEL_FINGERPRINT_MISMATCH 审计异常: {}", e.toString());
        }
    }
}
