/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

/**
 * S4 决策分类器 SPI（T4.2）——规则层判定 + ComplexityContext 生产.
 *
 * <p>默认实现 {@link RuleDecisionClassifier}（零成本）；S4b 决策模型分类器（T4.3）可选替换。
 * 两仓共用此 SPI，企业版可注入更精准档位，但不改变接口签名（不触发 SPI 版本 +1）。</p>
 *
 * @author Trunkline Team
 */
public interface RouterDecisionClassifier {

    /** 分类一次换模型决策。 */
    Classification classify(DecisionContext ctx);
}
