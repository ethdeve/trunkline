/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price.provider;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.model.InstanceKeys;
import org.unreal.modelrouter.router.model.ModelRouterProperties;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * S1 渠道比价路由（T4.1）——同模型多渠道按单价升序作<b>软权重</b>.
 *
 * <p>排序规则：有价渠道按单价升序在前；无价渠道保持原相对顺序置后（回落现状）。
 * 健康与延迟是调用方传入前的<b>硬约束</b>，本类只重排已通过硬约束的候选，不改变其成员。
 * 社区版 ChannelPriceProvider 恒 empty → 重排结果与入参逐元素一致（验收③）。</p>
 *
 * <p><b>不碰计价口径</b>：本类只影响选实例顺序，不接触 PriceResolver/PriceQuote/
 * 账本价格快照（不变量 2）。C 类开关 provider-price-routing.enabled 默认 false。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ProviderPriceWeighter {

    private final ObjectProvider<ChannelPriceProvider> priceProviderProvider;
    private final SavingsProperties properties;

    public ProviderPriceWeighter(final ObjectProvider<ChannelPriceProvider> priceProviderProvider,
                                 final SavingsProperties properties) {
        this.priceProviderProvider = priceProviderProvider;
        this.properties = properties;
    }

    /** 开关是否启用（C 类冷生效）。 */
    public boolean isEnabled() {
        return properties.isProviderPriceRoutingEnabled();
    }

    /**
     * T4.1 S1 软权重·加权随机口径（2026-12-13 接线）：按渠道单价<b>调整成员有效权重</b>.
     *
     * <p>{@link #orderByPrice} 的纯排序对 random/weighted-random 类策略（按 weight 加权随机、
     * 与顺序无关）不产生偏向，故路由接线使用本方法：候选<b>全部有价</b>时，最贵成员权重保持
     * 不变，其余成员按 {@code maxPrice / price} 倍数放大权重（上限 {@value #MAX_WEIGHT_SCALE}
     * 倍截断、下限 1），使选中概率 ∝ weight 向低价渠道偏移；任一成员无价 / 开关关 / 依赖缺失
     * 时逐元素原样返回（fail-soft，可用性不受影响）。健康/延迟硬约束在调用方前置。</p>
     *
     * <p>不改入参列表对象与其元素：对每个成员做 {@code copy()} 后覆盖 weight（与池路由
     * resolveCandidates 的 copy 纪律一致，避免污染共享配置对象）。不改计价口径（不变量 2）。</p>
     *
     * @param model     模型/池名（传给 {@link ChannelPriceProvider#resolve} 作参考）
     * @param instances 已收敛候选（健康过滤后）
     * @return 权重调整后的新列表（元素为副本）；无需调整时返回入参列表本身
     */
    public List<ModelRouterProperties.ModelInstance> applyPriceWeights(
            final String model, final List<ModelRouterProperties.ModelInstance> instances) {
        if (!isEnabled() || instances == null || instances.size() < 2) {
            return instances;
        }
        final ChannelPriceProvider provider = priceProviderProvider != null
                ? priceProviderProvider.getIfAvailable() : null;
        if (provider == null) {
            return instances;
        }
        final BigDecimal[] prices = new BigDecimal[instances.size()];
        BigDecimal maxPrice = null;
        for (int i = 0; i < instances.size(); i++) {
            BigDecimal price = null;
            try {
                price = provider.resolve(model, providerOf(instances.get(i))).orElse(null);
            } catch (final RuntimeException e) {
                price = null;
            }
            prices[i] = price;
            if (price != null && price.signum() > 0
                    && (maxPrice == null || price.compareTo(maxPrice) > 0)) {
                maxPrice = price;
            }
        }
        // 任一成员无价 / 全部同价 → 不调整（保持 fail-soft 与公平性）
        if (maxPrice == null) {
            return instances;
        }
        boolean allPriced = true;
        for (final BigDecimal p : prices) {
            if (p == null || p.signum() <= 0) {
                allPriced = false;
                break;
            }
        }
        if (!allPriced) {
            return instances;
        }
        boolean uniform = true;
        for (final BigDecimal p : prices) {
            if (p.compareTo(maxPrice) != 0) {
                uniform = false;
                break;
            }
        }
        if (uniform) {
            return instances;
        }
        final List<ModelRouterProperties.ModelInstance> result = new ArrayList<>(instances.size());
        for (int i = 0; i < instances.size(); i++) {
            final ModelRouterProperties.ModelInstance inst = instances.get(i);
            final BigDecimal scaled = maxPrice.divide(prices[i], 4, java.math.RoundingMode.HALF_UP);
            final double scale = Math.min(scaled.doubleValue(), MAX_WEIGHT_SCALE);
            final ModelRouterProperties.ModelInstance copy = inst.copy();
            copy.setWeight((int) Math.max(1, Math.round(inst.getWeight() * scale)));
            result.add(copy);
        }
        return result;
    }

    /** 单成员权重放大上限（防极端价差把流量几乎全部压向单渠道）。 */
    public static final double MAX_WEIGHT_SCALE = 8.0;

    /**
     * 按渠道单价软权重重排候选（纯函数，不改入参）.
     *
     * @param model     模型名
     * @param instances 已通过健康/延迟硬约束的候选
     * @return 重排后的候选（有价升序在前，无价置后保序）
     */
    public List<ModelRouterProperties.ModelInstance> orderByPrice(
            final String model, final List<ModelRouterProperties.ModelInstance> instances) {
        if (!isEnabled() || instances == null || instances.size() < 2) {
            return instances;
        }
        final ChannelPriceProvider provider = priceProviderProvider != null
                ? priceProviderProvider.getIfAvailable() : null;
        if (provider == null) {
            return instances;
        }
        final List<Weighted> weighted = new ArrayList<>();
        for (int i = 0; i < instances.size(); i++) {
            final ModelRouterProperties.ModelInstance inst = instances.get(i);
            BigDecimal price = null;
            try {
                price = provider.resolve(model, providerOf(inst)).orElse(null);
            } catch (final RuntimeException e) {
                price = null;
            }
            weighted.add(new Weighted(inst, price, i));
        }
        // 有价升序在前；无价按原顺序置后
        weighted.sort(Comparator.comparing(
                (Weighted w) -> w.price == null, Comparator.nullsFirst(Boolean::compareTo)
        ).thenComparing(w -> w.price == null ? BigDecimal.ZERO : w.price)
         .thenComparingInt(w -> w.originalIndex));
        final List<ModelRouterProperties.ModelInstance> result = new ArrayList<>(instances.size());
        weighted.forEach(w -> result.add(w.instance));
        return result;
    }

    /**
     * 价格硬约束：若选中渠道 P95 延迟升 &gt;10%（latencyFactor），价格权重被压制。
     *
     * <p>本方法是给调用方的硬约束判定工具：{@code priceWeightAllowed=true} 时才应用软权重，
     * 否则回落现状顺序。延迟因子由调用方从监控注入（如 1.15 表示升 15%）。</p>
     *
     * @param latencyFactor 选中渠道相对基线延迟倍率（1.0=持平）
     * @return true 允许价格权重生效；false 压制
     */
    public static boolean priceWeightAllowed(final double latencyFactor) {
        return latencyFactor <= 1.10;
    }

    /** 从实例 tags 取渠道标识（provider 标签）；无标签回退实例名。 */
    private static String providerOf(final ModelRouterProperties.ModelInstance inst) {
        final Map<String, String> tags = inst.getTags();
        if (tags != null) {
            final String p = tags.get("provider");
            if (p != null && !p.isBlank()) {
                return p;
            }
        }
        return InstanceKeys.resolve(inst);
    }

    private record Weighted(ModelRouterProperties.ModelInstance instance, BigDecimal price,
                            int originalIndex) {
    }
}
