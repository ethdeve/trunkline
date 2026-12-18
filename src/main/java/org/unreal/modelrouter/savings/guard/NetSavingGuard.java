/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.guard;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * S4 净节省守卫（T4.2，所有换模型前置）.
 *
 * <p>换模型必须同时满足四条净节省规则，任一不满足即拒绝；<b>无价 fail-closed</b>
 * （验收：无价 → PRICE_UNAVAILABLE，绝不 allowed）：</p>
 * <ol>
 *   <li>规则层分类 DENY → 直接拒绝（RULE_DENY）；</li>
 *   <li>价格层：costA/costB 按 usage×单价算（缓存命中按 cacheHitUnitPrice 加权）；</li>
 *   <li>四条：Save=costA−costB−SwitchPenalty&gt;0；Save/costA≥minSavingRatio；
 *       剩余轮次×稳态节省&gt;SwitchPenalty（无会话数据视为满足，步骤一）；
 *       同系列优先（跨厂商要求更高边际）；</li>
 *   <li>价单调：costB ≤ costA×maxFallbackCostRatio（v1.3 归本卡消费 S0 遗留配置）。</li>
 * </ol>
 *
 * <p><b>显式指定模型</b>由 S5 调用方保证不进本守卫（模型不重写）；本守卫不感知该语义。
 * 价格来自企业版 PriceResolver SPI，社区版空实现 → 一律 PRICE_UNAVAILABLE（安全默认）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class NetSavingGuard {

    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1000L);

    private final ObjectProvider<PriceResolver> priceResolverProvider;
    private final ObjectProvider<DecisionModelClassifier> decisionModelProvider;
    private final RuleDecisionClassifier ruleClassifier;
    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public NetSavingGuard(final ObjectProvider<PriceResolver> priceResolverProvider,
                          final ObjectProvider<DecisionModelClassifier> decisionModelProvider,
                          final RuleDecisionClassifier ruleClassifier,
                          final SavingsConfigService configService,
                          final SavingsProperties properties) {
        this.priceResolverProvider = priceResolverProvider;
        this.decisionModelProvider = decisionModelProvider;
        this.ruleClassifier = ruleClassifier;
        this.configService = configService;
        this.properties = properties;
    }

    /** 评估一次换模型决策。 */
    public NetSavingDecision evaluate(final DecisionContext ctx) {
        if (ctx == null) {
            return NetSavingDecision.deny("MISSING_CONTEXT");
        }
        // 1) 规则层：classifier=decision-model 且实现可用时用决策模型，否则零成本规则分类器
        final RouterDecisionClassifier classifier = resolveClassifier();
        final Classification classification = classifier.classify(ctx);
        if (classification.verdict() == Classification.Verdict.DENY) {
            return NetSavingDecision.deny("RULE_DENY:" + classification.reason());
        }
        // 2) 价格层（无价 fail-closed）
        final PriceResolver resolver = priceResolverProvider != null
                ? priceResolverProvider.getIfAvailable() : null;
        if (resolver == null) {
            return NetSavingDecision.deny("PRICE_UNAVAILABLE");
        }
        final PriceResolver.PricingContext ctxA = PriceResolver.PricingContext.of(ctx.tenantId(), ctx.modelA());
        final PriceResolver.PricingContext ctxB = PriceResolver.PricingContext.of(ctx.tenantId(), ctx.modelB());
        final Optional<PriceResolver.PricingResult> pa;
        final Optional<PriceResolver.PricingResult> pb;
        try {
            pa = resolver.resolvePricing(ctxA, ctx.promptTokens(), ctx.completionTokens(), ctx.cachedTokens());
            pb = resolver.resolvePricing(ctxB, ctx.promptTokens(), ctx.completionTokens(), ctx.cachedTokens());
        } catch (final RuntimeException e) {
            return NetSavingDecision.deny("PRICE_UNAVAILABLE");
        }
        if (pa.isEmpty() || pb.isEmpty()) {
            return NetSavingDecision.deny("PRICE_UNAVAILABLE");
        }

        // 3) 金额：cost = prompt×输入价 + completion×输出价（/1000），缓存命中用 cacheHitUnitPrice 覆盖输入价
        final BigDecimal costA = cost(pa.get(), ctx);
        final BigDecimal costB = cost(pb.get(), ctx);
        // SwitchPenalty：缓存失效后须在换后模型上重新写入，按换后模型输入价计
        // （与企业 EnterpriseSavingCalculator 同口径——实际模型价）。
        final BigDecimal switchPenalty = switchPenalty(pb.get(), ctx);
        final BigDecimal save = costA.subtract(costB).subtract(switchPenalty);

        // 3.5) 步骤二（2026-12-13）：S5 改写决策点在请求前，token 数不可知（ctx 全 0）时
        // 金额判定退化为<b>单价单调校验</b>——两侧单价均不高于原模型/池才放行（与 S0 降级链
        // 价格守卫同理念）。否则 cost 恒 0 → save 恒 0 → 恒 NET_LOSS，S5 对池名请求全量拒死。
        if (ctx.promptTokens() <= 0 && ctx.completionTokens() <= 0) {
            final boolean monotonic =
                    pb.get().quote().priceOutput().compareTo(pa.get().quote().priceOutput()) <= 0
                            && pb.get().quote().priceInput().compareTo(pa.get().quote().priceInput()) <= 0;
            if (!monotonic) {
                return NetSavingDecision.deny("UNIT_PRICE_REGRESSION");
            }
            return NetSavingDecision.allow(BigDecimal.ZERO, 0,
                    pa.get().detail() != null ? pa.get().detail().mode() + "#unit-price" : "unit-price");
        }

        // 价单调：costB ≤ costA × maxFallbackCostRatio（S0 遗留配置归本卡）。
        // 放在 save 判定之前，使「换更贵模型」得到精确的 COST_RATIO_EXCEEDED 细分。
        final BigDecimal maxRatio = configService.getBigDecimal(
                SavingsConfigKeys.FALLBACK_MAX_COST_RATIO.fullKey());
        if (costB.compareTo(costA.multiply(maxRatio)) > 0) {
            return NetSavingDecision.deny("COST_RATIO_EXCEEDED");
        }
        // 净节省 > 0
        if (save.signum() <= 0) {
            return NetSavingDecision.deny("NET_LOSS");
        }
        // Save / Cost(A) ≥ minSavingRatio
        final BigDecimal minRatio = configService.getBigDecimal(
                SavingsConfigKeys.GUARD_MIN_SAVING_RATIO.fullKey());
        if (costA.signum() <= 0 || save.divide(costA, 6, RoundingMode.HALF_UP).compareTo(minRatio) < 0) {
            return NetSavingDecision.deny("NET_LOSS");
        }
        // 规则3：剩余轮次×稳态节省 > SwitchPenalty（无会话数据时视为满足，步骤一）
        int payback = 0;
        if (ctx.remainingTurns() != null) {
            final BigDecimal steadySaving = costA.subtract(costB);
            final BigDecimal totalPayback = steadySaving.multiply(BigDecimal.valueOf(ctx.remainingTurns()));
            if (switchPenalty.signum() > 0 && totalPayback.compareTo(switchPenalty) < 0) {
                return NetSavingDecision.deny("NET_LOSS");
            }
            if (steadySaving.signum() > 0) {
                payback = BigDecimal.ONE.divide(steadySaving, 0, RoundingMode.CEILING).intValue();
            }
        }
        final String source = pa.get().detail() != null ? pa.get().detail().mode() : null;
        return NetSavingDecision.allow(save, payback, source);
    }

    /** 按配置选择分类器：decision-model 且 bean 存在时用它，否则规则分类器。 */
    private RouterDecisionClassifier resolveClassifier() {
        if ("decision-model".equalsIgnoreCase(properties.getClassifier())
                && decisionModelProvider != null) {
            final DecisionModelClassifier dm = decisionModelProvider.getIfAvailable();
            if (dm != null) {
                return dm;
            }
        }
        return ruleClassifier;
    }

    /** 计算一次用量成本（¥）：prompt×输入价 + completion×输出价，缓存命中按真实 token 占比加权。 */
    private BigDecimal cost(final PriceResolver.PricingResult pricing, final DecisionContext ctx) {
        final PriceQuote quote = pricing.quote();
        BigDecimal inputPrice = quote.priceInput();
        final PriceResolver.PriceDetail detail = pricing.detail();
        if (detail != null && detail.cacheHitUnitPrice() != null
                && ctx.cachedTokens() > 0 && ctx.promptTokens() > 0) {
            // C2（2026-12-14 评审修复）：命中/未命中按真实 token 占比加权平均——
            // cached×hit + (prompt−cached)×fullInput，再除以 prompt。原实现
            // max(inputPrice, hit) 完全忽略缓存节省，方向偏保守、会误杀合法降档。
            final BigDecimal hit = new BigDecimal(detail.cacheHitUnitPrice());
            final BigDecimal cached = BigDecimal.valueOf(
                    Math.min(ctx.cachedTokens(), ctx.promptTokens()));
            final BigDecimal miss = BigDecimal.valueOf(ctx.promptTokens()).subtract(cached);
            inputPrice = hit.multiply(cached).add(inputPrice.multiply(miss))
                    .divide(BigDecimal.valueOf(ctx.promptTokens()), 8, RoundingMode.HALF_UP);
        }
        final BigDecimal promptCost = BigDecimal.valueOf(ctx.promptTokens())
                .multiply(inputPrice).divide(THOUSAND, 8, RoundingMode.HALF_UP);
        final BigDecimal completionCost = BigDecimal.valueOf(ctx.completionTokens())
                .multiply(quote.priceOutput()).divide(THOUSAND, 8, RoundingMode.HALF_UP);
        return promptCost.add(completionCost);
    }

    /** SwitchPenalty：缓存重建成本 = 重建次数 × 缓存命中 token × 换后模型输入价 / 1000（近似）。 */
    private BigDecimal switchPenalty(final PriceResolver.PricingResult pricing,
                                     final DecisionContext ctx) {
        if (ctx.cacheRebuildCount() == null || ctx.cacheRebuildCount() <= 0) {
            return BigDecimal.ZERO;
        }
        final BigDecimal inputPrice = pricing.quote().priceInput();
        return BigDecimal.valueOf(ctx.cachedTokens())
                .multiply(BigDecimal.valueOf(ctx.cacheRebuildCount()))
                .multiply(inputPrice).divide(THOUSAND, 8, RoundingMode.HALF_UP);
    }
}
