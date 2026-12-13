/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.util.Map;

/**
 * G5 白名单策略校验守卫（T2.4）——按 dry-run/canary/enforce/rollback 决定是否拦截.
 *
 * <p>判定是<b>纯函数</b>（给定状态/请求哈希/是否违规即可判定，零 IO），便于单测锁定
 * 四个验收断言。canary 用请求标识的稳定哈希取模，保证同一请求在多副本判定一致
 * （不用随机数，避免同请求在不同副本一会拦一会放）。</p>
 *
 * <p>DRY_RUN / ROLLBACK 只审计不拦截；CANARY 按比例；ENFORCE 全拦。违规记
 * {@code SYSTEM_MAINTENANCE + action=WHITELIST_VIOLATION}（不碰 V1 baseline/哈希链）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class WhitelistPolicyGuard {

    private final ObjectProvider<SecurityAuditService> auditProvider;
    private final SavingsConfigService configService;

    public WhitelistPolicyGuard(final ObjectProvider<SecurityAuditService> auditProvider,
                                final SavingsConfigService configService) {
        this.auditProvider = auditProvider;
        this.configService = configService;
    }

    /**
     * 是否拦截本次违规（纯函数）。
     *
     * @param state         策略状态
     * @param canaryPercent canary 比例（0~100）
     * @param requestKey    请求稳定键（canary 分桶；null → 桶 0）
     * @param violated      是否违规
     * @return true 拦截；dry-run/rollback 恒 false
     */
    public static boolean shouldBlock(final PolicyStateMachine.State state, final int canaryPercent,
                                      final String requestKey, final boolean violated) {
        if (!violated) {
            return false;
        }
        return switch (state) {
            case DRY_RUN, ROLLBACK -> false;
            case CANARY -> bucket(requestKey) < Math.max(0, Math.min(100, canaryPercent));
            case ENFORCE -> true;
        };
    }

    /**
     * 综合 ApiKey 白名单判定：模型分组 + 端点两个维度。
     *
     * @param apiKey    密钥（null 视为无授权信息 → 不额外限制）
     * @param modelName 请求的模型分组名
     * @param endpoint  请求端点路径
     * @return 是否违规（白名单非空且不在名单内）
     */
    public static boolean violates(final ApiKey apiKey, final String modelName, final String endpoint) {
        if (apiKey == null) {
            return false;
        }
        final boolean modelOk = apiKey.isModelAllowed(modelName);
        final boolean endpointOk = apiKey.getAllowedEndpoints() == null
                || apiKey.getAllowedEndpoints().isEmpty()
                || endpoint != null && apiKey.getAllowedEndpoints().contains(endpoint);
        return !modelOk || !endpointOk;
    }

    /** 当前策略状态（B 类白名单模式热改）。 */
    public PolicyStateMachine.State currentState() {
        return PolicyStateMachine.parse(
                configService.getEnum(SavingsConfigKeys.WHITELIST_MODE.fullKey()));
    }

    /** canary 比例哈希判定：请求键稳定映射到 0~99，&lt; canaryPercent 命中拦截桶。 */
    static int bucket(final String requestKey) {
        if (requestKey == null || requestKey.isBlank()) {
            return 0;
        }
        return Math.floorMod(requestKey.hashCode(), 100);
    }

    /** 记录一次违规审计（只带状态/版本/请求键，不带敏感内容）。 */
    public void auditViolation(final PolicyStateMachine.State state, final int version,
                               final String requestKey, final boolean blocked) {
        final SecurityAuditService audit = auditProvider != null
                ? auditProvider.getIfAvailable() : null;
        if (audit == null) {
            return;
        }
        try {
            final Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("policyState", state.name());
            data.put("policyVersion", version);
            data.put("blocked", blocked);
            audit.recordEvent(SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action("WHITELIST_VIOLATION")
                    .resource(requestKey)
                    .details("白名单策略 " + state.name() + " v" + version + (blocked ? " 拦截" : " 观测"))
                    .additionalData(data)
                    .success(!blocked)
                    .build())
                    .subscribe(v -> { }, e -> { });
        } catch (final RuntimeException e) {
            // 观测组件不进请求关键路径
        }
    }
}
