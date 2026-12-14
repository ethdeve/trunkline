/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.rule;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.billing.price.provider.CapabilityFloorContext;
import org.unreal.modelrouter.billing.price.provider.ProviderPriceWeighter;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.guard.DecisionContext;
import org.unreal.modelrouter.savings.guard.NetSavingDecision;
import org.unreal.modelrouter.savings.guard.NetSavingGuard;

/**
 * S5 语义路由降档守卫（T4.4）——规则命中动作执行前强制过 S4.
 *
 * <p>{@code routing.enabled}（A 类全局总闸，默认 false）关闭时，本守卫恒放行，规则引擎行为
 * 与改前逐条一致（验收④）。开启后：显式指定模型（{@code explicitModel=true}）永不重写
 * （验收②）；规则目标模型经 {@link NetSavingGuard#evaluate} 判定，allowed=false 则不重写
 * 并记录 trace 原因（验收①）；同会话逐跳切换由调用方保证（会话内不重复调用本守卫）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class SemanticRoutingGuard {

    private final NetSavingGuard netSavingGuard;
    private final SavingsConfigService configService;
    private final SavingsProperties properties;
    private final ModelCapabilityProfileService profileService;

    public SemanticRoutingGuard(final NetSavingGuard netSavingGuard,
                                final SavingsConfigService configService,
                                final SavingsProperties properties) {
        this(netSavingGuard, configService, properties, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SemanticRoutingGuard(final NetSavingGuard netSavingGuard,
                                final SavingsConfigService configService,
                                final SavingsProperties properties,
                                final org.springframework.beans.factory.ObjectProvider<ModelCapabilityProfileService>
                                        profileServiceProvider) {
        this.netSavingGuard = netSavingGuard;
        this.configService = configService;
        this.properties = properties;
        this.profileService = profileServiceProvider == null
                ? null : profileServiceProvider.getIfAvailable();
    }

    /** 路由总闸是否启用（A 类，多副本 Redis 事实源；yml 静态默认 false）。 */
    public boolean isRoutingEnabled() {
        return configService.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey());
    }

    /**
     * 是否允许把模型重写为目标模型（动作执行前调用）.
     *
     * @param originalModel 原请求模型（modelA）
     * @param targetModel   规则目标模型（modelB）
     * @param explicitModel 请求是否显式指定了模型（true 永不重写）
     * @param ctx           已构造的 S4 决策上下文（token/taskType/headers 等）
     * @return 允许结果（含 trace 原因）
     */
    public GuardResult allowRewrite(final String originalModel, final String targetModel,
                                    final boolean explicitModel, final DecisionContext ctx) {
        return allowRewrite(originalModel, targetModel, explicitModel, ctx, null);
    }

    /** T2：S5 目标能力校验（S4 金额守卫通过后、改写前），floor 为空/总闸关时行为与 4 参一致。 */
    public GuardResult allowRewrite(final String originalModel, final String targetModel,
                                    final boolean explicitModel, final DecisionContext ctx,
                                    final CapabilityFloorContext floor) {
        if (!isRoutingEnabled()) {
            return GuardResult.pass("ROUTING_DISABLED");
        }
        if (explicitModel || targetModel == null || targetModel.isBlank()
                || targetModel.equals(originalModel)) {
            return GuardResult.block("EXPLICIT_MODEL_OR_NOOP");
        }
        final NetSavingDecision decision = netSavingGuard.evaluate(ctx);
        if (!decision.allowed()) {
            return GuardResult.block("S4_" + decision.reason());
        }
        final boolean floorEnabled = configService.getBool(SavingsConfigKeys.CAPABILITY_FLOOR_ENABLED.fullKey());
        if (!floorEnabled || floor == null || floor.isEmpty() || profileService == null) {
            return GuardResult.pass("S4_ALLOW");
        }
        final var profile = profileService.findByModelName(targetModel).orElse(null);
        if (profile == null) {
            return GuardResult.pass("S4_ALLOW"); // unknown ≠ false：长尾模型不拒改写
        }
        if (!ProviderPriceWeighter.meetsFloor(profile, floor)) {
            // v2.1 T2：拒写原因由 ModelServiceRegistry 写入请求级 headers 传递（不再走
            // ThreadLocal——守卫线程与账单落库线程在 WebFlux 下不同，ThreadLocal 会丢且串请求）
            return GuardResult.block("S5_CAPABILITY_FLOOR");
        }
        return GuardResult.pass("S4_ALLOW");
    }

    /** 守卫结果。 */
    public record GuardResult(boolean allowRewrite, String traceReason) {
        public static GuardResult pass(final String reason) {
            return new GuardResult(true, reason);
        }
        public static GuardResult block(final String reason) {
            return new GuardResult(false, reason);
        }
    }
}
