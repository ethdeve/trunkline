/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

/**
 * S4 分类器判定结果（T4.2）.
 *
 * <p>三态：ALLOW（规则层明确可换）、DENY（规则层明确拒绝）、ABSTAIN（规则层无数据，
 * 交价格层/上层决策）。{@link ComplexityContext} 三值是 S5 语义路由
 * （{@code RuleEngineService.evaluate}）消费的唯一生产者（v1.3 M2：不新建第二个 Holder）。</p>
 *
 * @author Trunkline Team
 */
public record Classification(Verdict verdict, String reason, ComplexityContext complexity) {

    /** 规则层三态。 */
    public enum Verdict {
        ALLOW, DENY, ABSTAIN
    }

    /** 复杂度 / 成本档位 / 预算压力三值（S5 条件判定输入）。 */
    public record ComplexityContext(String complexityLevel, String costTier, String budgetPressure) {
        /** 空档位（灰度安全态：S5 三条件不命中）。 */
        public static ComplexityContext empty() {
            return new ComplexityContext("unknown", "UNKNOWN", "none");
        }
    }

    public static Classification allow(final String reason, final ComplexityContext complexity) {
        return new Classification(Verdict.ALLOW, reason, complexity);
    }

    public static Classification deny(final String reason, final ComplexityContext complexity) {
        return new Classification(Verdict.DENY, reason, complexity);
    }

    public static Classification abstain(final String reason, final ComplexityContext complexity) {
        return new Classification(Verdict.ABSTAIN, reason, complexity);
    }
}
