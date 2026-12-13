/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.health;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.circuitbreaker.CircuitBreakerManager;
import org.unreal.modelrouter.router.model.InstanceKeys;
import org.unreal.modelrouter.router.model.ModelRouterProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * G9 健康检查前置路由（T2.5）——实例选择前剔除不健康实例.
 *
 * <p>本类是<b>可选的候选预过滤器</b>（C 类开关 health-first.enabled，默认 false）：
 * 开关关闭或熔断器未装配时原样返回入参（逐字节一致，验收③零回归）。开启时按传入的
 * 健康判定 {@code healthPredicate} 过滤候选——判定由调用方注入（复用
 * {@link CircuitBreakerManager#canExecute(String, String)} 等业务事实源，本类不自建健康标准）。</p>
 *
 * <p><b>不熔断兜底</b>：过滤后候选为空时不返回 null 让上游误判 503，而是回退原始候选列表
 * 交给后续既有逻辑处理（健康过滤是"更好"而非"必须"，避免全不健康时改变错误语义）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class HealthFirstRouterFilter {

    private final SavingsProperties properties;
    private final ObjectProvider<CircuitBreakerManager> circuitBreakerProvider;

    public HealthFirstRouterFilter(final SavingsProperties properties,
                                   final ObjectProvider<CircuitBreakerManager> circuitBreakerProvider) {
        this.properties = properties;
        this.circuitBreakerProvider = circuitBreakerProvider;
    }

    /** 开关是否启用（C 类冷生效）。 */
    public boolean isEnabled() {
        return properties.isHealthFirstEnabled();
    }

    /**
     * 过滤不健康候选（纯函数式；无健康判定器时原样返回）.
     *
     * @param instances      原始候选
     * @param healthPredicate 健康判定，true=健康可路由；null 时原样返回
     * @return 健康候选（过滤后为空则回退原始列表）
     */
    public List<ModelRouterProperties.ModelInstance> filter(
            final List<ModelRouterProperties.ModelInstance> instances,
            final Predicate<ModelRouterProperties.ModelInstance> healthPredicate) {
        if (!isEnabled() || instances == null || instances.isEmpty() || healthPredicate == null) {
            return instances;
        }
        final List<ModelRouterProperties.ModelInstance> healthy = new ArrayList<>();
        for (final ModelRouterProperties.ModelInstance inst : instances) {
            if (inst != null && healthPredicate.test(inst)) {
                healthy.add(inst);
            }
        }
        return healthy.isEmpty() ? instances : healthy;
    }

    /**
     * 基于熔断器的健康判定器（复用既有 canExecute，不自建健康标准）.
     *
     * @return 判定器；熔断器未装配时恒 true（不误剔除）
     */
    public Predicate<ModelRouterProperties.ModelInstance> circuitBreakerPredicate() {
        final CircuitBreakerManager breaker = circuitBreakerProvider != null
                ? circuitBreakerProvider.getIfAvailable() : null;
        if (breaker == null) {
            return inst -> true;
        }
        return inst -> breaker.canExecute(InstanceKeys.resolve(inst), instanceUrl(inst));
    }

    /** 提取实例 URL 作为熔断键兜底。 */
    private static String instanceUrl(final ModelRouterProperties.ModelInstance inst) {
        if (inst == null) {
            return null;
        }
        try {
            return inst.getBaseUrl();
        } catch (final RuntimeException e) {
            return null;
        }
    }
}
