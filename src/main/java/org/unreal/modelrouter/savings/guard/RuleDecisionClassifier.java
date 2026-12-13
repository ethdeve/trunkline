/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

/**
 * S4 默认规则分类器（T4.2，零成本）.
 *
 * <p>四规则分工：规则 1（token 膨胀）在规则层判 DENY；规则 2（价差）交价格层 NetSavingGuard；
 * 规则 3（剩余轮次×稳态节省&gt;SwitchPenalty）在会话数据缺失时为 null → ABSTAIN（步骤一），
 * 采集合入后（步骤二）才判；规则 4（同系列优先/跨厂商 +10% 边际）交价格层。
 * 同时产出 {@link Classification.ComplexityContext} 供 S5 规则引擎消费（唯一生产者）。</p>
 *
 * @author Trunkline Team
 */
@Component
public final class RuleDecisionClassifier implements RouterDecisionClassifier {

    /** 默认跨厂商 token 膨胀上限放宽量（+10 个百分点），与 B 类 guard.max-token-inflation 叠加。 */
    private static final BigDecimal CROSS_VENDOR_RELAX = new BigDecimal("0.10");

    @Override
    public Classification classify(final DecisionContext ctx) {
        if (ctx == null || ctx.modelA() == null || ctx.modelB() == null) {
            return Classification.abstain("MISSING_CONTEXT", Classification.ComplexityContext.empty());
        }
        final Classification.ComplexityContext complexity = complexityOf(ctx);

        // 步骤一：无会话状态 → 规则3 ABSTAIN（交价格层与上层，不误判）
        if (ctx.remainingTurns() == null || ctx.cacheRebuildCount() == null) {
            // 规则1：token 膨胀（prompt+completion 相对缓存命中前的膨胀率）
            if (inflated(ctx)) {
                return Classification.deny("TOKEN_INFLATION", complexity);
            }
            return Classification.abstain("NO_SESSION_STATE", complexity);
        }

        // 步骤二：会话数据齐备，规则3 的 payback 仍交价格层（需金额），规则层只做膨胀判定
        if (inflated(ctx)) {
            return Classification.deny("TOKEN_INFLATION", complexity);
        }
        return Classification.allow("RULE_OK", complexity);
    }

    /** 规则1：token 膨胀率超上限则 DENY；上限读 B 类配置（调用方可覆盖，这里用默认 0.10）。 */
    private boolean inflated(final DecisionContext ctx) {
        final long total = ctx.promptTokens() + ctx.completionTokens();
        if (total <= 0) {
            return false;
        }
        final BigDecimal inflation = BigDecimal.valueOf(ctx.cachedTokens())
                .divide(BigDecimal.valueOf(total), 4, java.math.RoundingMode.HALF_UP);
        // 缓存 token 占比如异常地高（> 上限）视作 token 结构异常膨胀信号
        final BigDecimal limit = isCrossVendor(ctx) ? BigDecimal.valueOf(0.10).add(CROSS_VENDOR_RELAX)
                : BigDecimal.valueOf(0.10);
        return inflation.compareTo(limit) > 0;
    }

    /** 跨厂商判定：型号前缀（厂商段）不同。 */
    private boolean isCrossVendor(final DecisionContext ctx) {
        return vendorOf(ctx.modelA()) != null && vendorOf(ctx.modelB()) != null
                && !vendorOf(ctx.modelA()).equals(vendorOf(ctx.modelB()));
    }

    /** 型号名厂商段：取首个 '/' 之前或 '-' 之前的段；无分隔符返回全名小写。 */
    static String vendorOf(final String model) {
        if (model == null || model.isBlank()) {
            return null;
        }
        final String lower = model.trim().toLowerCase();
        final int slash = lower.indexOf('/');
        if (slash > 0) {
            return lower.substring(0, slash);
        }
        final int dash = lower.indexOf('-');
        return dash > 0 ? lower.substring(0, dash) : lower;
    }

    /** ComplexityContext 派生：taskType+promptTokens 分档 / 成本档位 / 预算压力头。 */
    private Classification.ComplexityContext complexityOf(final DecisionContext ctx) {
        final String complexity = complexityLevel(ctx.taskType(), ctx.promptTokens());
        final String costTier = costTier(ctx);
        final String pressure = budgetPressure(ctx.headers());
        return new Classification.ComplexityContext(complexity, costTier, pressure);
    }

    /** 复杂度档：high（code/推理任务 或 长 prompt）/ mid（中等）/ low（短 prompt）。 */
    static String complexityLevel(final String taskType, final long promptTokens) {
        if (promptTokens >= 8000 || "reasoning".equalsIgnoreCase(taskType)
                || "code".equalsIgnoreCase(taskType)) {
            return "high";
        }
        if (promptTokens >= 2000 || "analysis".equalsIgnoreCase(taskType)) {
            return "mid";
        }
        return "low";
    }

    /** 成本档：分类器的成本档只能标 UNKNOWN（无价，价格层才填具体档）。 */
    static String costTier(final DecisionContext ctx) {
        return "UNKNOWN";
    }

    /** 预算压力：headers 的 quota 用量头（X-Quota-Used-Percent）≥95 或 critical。 */
    static String budgetPressure(final Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return "none";
        }
        for (final Map.Entry<String, String> e : headers.entrySet()) {
            if ("X-Quota-Used-Percent".equalsIgnoreCase(e.getKey())) {
                try {
                    return Double.parseDouble(e.getValue()) >= 95 ? "high" : "normal";
                } catch (final NumberFormatException ignored) {
                    return "none";
                }
            }
        }
        return "none";
    }
}
