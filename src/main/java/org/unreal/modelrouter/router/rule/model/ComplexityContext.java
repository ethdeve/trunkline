/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.rule.model;

/**
 * S5 语义路由档位上下文（T4.4）——三条件判定的输入.
 *
 * <p><b>唯一生产者</b>：T4.2 的 {@code RouterDecisionClassifier.classify(DecisionContext)}
 * 返回的 {@code Classification.complexity()}。不新建 ClassificationContextHolder ThreadLocal
 * （避免跨线程丢失与"取不到恒 null"）；在调用 evaluate 前就地构造、参数传递。</p>
 *
 * <p>空 Context（{@link #empty()}）下三条件不命中、规则跳过——灰度安全态。</p>
 *
 * @author Trunkline Team
 */
public record ComplexityContext(String complexityLevel, String costTier, String budgetPressure) {

    /** 空上下文：complexity=unknown / cost=UNKNOWN / budget=none，三条件均不命中。 */
    public static ComplexityContext empty() {
        return new ComplexityContext("unknown", "UNKNOWN", "none");
    }

    /** 是否为空上下文（全为未知）。 */
    public boolean isEmpty() {
        return "unknown".equalsIgnoreCase(complexityLevel)
                && "UNKNOWN".equalsIgnoreCase(costTier)
                && "none".equalsIgnoreCase(budgetPressure);
    }
}
