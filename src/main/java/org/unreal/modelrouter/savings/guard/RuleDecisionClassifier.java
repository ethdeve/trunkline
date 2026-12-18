/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * S4 默认规则分类器（T4.2，零成本）.
 *
 * <p>四规则分工：规则 1（token 膨胀）在当前步骤一无「换后实测 token」信号，按方法论定义
 * （跨厂商 tokenizer 导致的 token 数变化）无法计算，此处不再用「缓存命中占比」代替——该比值既非
 * token 膨胀，又与价格层 {@code NetSavingGuard.switchPenalty} 重复计罚缓存重建成本；规则 1
 * 暂交价格层的金额判定（步骤二采集真实 usage 后按 actualTokens/baselineTokens-1 接线）；
 * 规则 2（价差）交价格层 NetSavingGuard；
 * 规则 3（剩余轮次×稳态节省&gt;SwitchPenalty）在会话数据缺失时为 null → ABSTAIN（步骤一），
 * 采集合入后（步骤二）才判；规则 4（同系列优先/跨厂商 +10% 边际）交价格层。
 * 同时产出 {@link Classification.ComplexityContext} 供 S5 规则引擎消费（唯一生产者）。</p>
 *
 * @author Trunkline Team
 */
@Component
public final class RuleDecisionClassifier implements RouterDecisionClassifier {

    @Override
    public Classification classify(final DecisionContext ctx) {
        if (ctx == null || ctx.modelA() == null || ctx.modelB() == null) {
            return Classification.abstain("MISSING_CONTEXT", Classification.ComplexityContext.empty());
        }
        final Classification.ComplexityContext complexity = complexityOf(ctx);

        // 步骤一：无会话状态 → 规则3 ABSTAIN（交价格层与上层，不误判）
        // 规则1（token 膨胀）同理 ABSTAIN：无换后实测 token，不能用缓存命中占比代替
        // （既非 token 膨胀定义，又与价格层 switchPenalty 对缓存重建重复计罚）。
        if (ctx.remainingTurns() == null || ctx.cacheRebuildCount() == null) {
            return Classification.abstain("NO_SESSION_STATE", complexity);
        }
        // 步骤二：会话数据齐备，规则3 的 payback 与规则1 的 token 膨胀均交价格层（需金额/真实 usage）
        return Classification.allow("RULE_OK", complexity);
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
