/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.util.Optional;

/**
 * S4b 决策模型分类器（T4.3，可选 P3）.
 *
 * <p>当 {@code trunkline.savings.classifier=decision-model} 时替代默认规则分类器：调用小模型
 * 在规则分不清时做判定。端点由 {@code trunkline.savings.classifier.endpoint} 配置
 * （<b>不写死任何虚构路径</b>），未配置时降级为委托规则分类器（零外部调用）。
 * 决策记录 model_version（锁版本不用 alias），本 OSS 类只定义协议与降级，真实推理通道由
 * 企业版/调用方注入 {@link DecisionModelClient}。</p>
 *
 * @author Trunkline Team
 */
@Component
public final class DecisionModelClassifier implements RouterDecisionClassifier {

    /** 决策模型调用契约（企业版实现）。 */
    public interface DecisionModelClient {
        /** @return 分类结果；不可用时 empty（降级规则分类器）。 */
        Optional<Classification> classify(DecisionContext ctx, String modelVersion, String endpoint);
    }

    private final ObjectProvider<DecisionModelClient> clientProvider;
    private final SavingsProperties properties;
    private final RuleDecisionClassifier fallback;

    public DecisionModelClassifier(final ObjectProvider<DecisionModelClient> clientProvider,
                                   final SavingsProperties properties,
                                   final RuleDecisionClassifier fallback) {
        this.clientProvider = clientProvider;
        this.properties = properties;
        this.fallback = fallback;
    }

    /** 是否启用决策模型（C 类 classifier=decision-model）。 */
    public boolean isEnabled() {
        return "decision-model".equalsIgnoreCase(properties.getClassifier());
    }

    @Override
    public Classification classify(final DecisionContext ctx) {
        if (!isEnabled()) {
            return fallback.classify(ctx);
        }
        final DecisionModelClient client = clientProvider != null
                ? clientProvider.getIfAvailable() : null;
        if (client == null) {
            return fallback.classify(ctx);  // 无推理通道 → 零成本规则兜底
        }
        final String version = properties.getBillPriceTableVersion(); // 锁版本锚点（非 alias）
        try {
            return client.classify(ctx, version, properties.getClassifierEndpoint())
                    .orElseGet(() -> fallback.classify(ctx));
        } catch (final RuntimeException e) {
            return fallback.classify(ctx);
        }
    }
}
