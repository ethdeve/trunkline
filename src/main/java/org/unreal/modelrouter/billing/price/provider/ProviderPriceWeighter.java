/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price.provider;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.router.model.InstanceKeys;
import org.unreal.modelrouter.router.model.ModelRouterProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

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
    private final ObjectProvider<ModelCapabilityProfileService> profileServiceProvider;
    private final SavingsProperties properties;
    /** B1：能力下限总闸走热配置（A 类），与 S5 侧同源；null 时回落 properties（兼容旧构造）。 */
    private final SavingsConfigService configService;

    /** 兼容旧构造（单测用）：configService=null → 能力下限开关回落 properties 静态值。 */
    public ProviderPriceWeighter(final ObjectProvider<ChannelPriceProvider> priceProviderProvider,
                                 final SavingsProperties properties) {
        this(priceProviderProvider, null, properties, null);
    }

    /** 兼容旧构造（带画像服务、无热配置）：configService=null → 回落 properties。 */
    public ProviderPriceWeighter(final ObjectProvider<ChannelPriceProvider> priceProviderProvider,
                                 final ObjectProvider<ModelCapabilityProfileService> profileServiceProvider,
                                 final SavingsProperties properties) {
        this(priceProviderProvider, profileServiceProvider, properties, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ProviderPriceWeighter(final ObjectProvider<ChannelPriceProvider> priceProviderProvider,
                                 final ObjectProvider<ModelCapabilityProfileService> profileServiceProvider,
                                 final SavingsProperties properties,
                                 final SavingsConfigService configService) {
        this.priceProviderProvider = priceProviderProvider;
        this.profileServiceProvider = profileServiceProvider;
        this.properties = properties;
        this.configService = configService;
    }

    /** 价格路由开关（C 类冷生效，原样）。 */
    public boolean isEnabled() {
        return properties.isProviderPriceRoutingEnabled();
    }

    /**
     * 能力下限总闸（#47 A 类热改，默认 false）.
     *
     * <p>B1 修复：与 S5 侧同源走 {@link SavingsConfigService#getBool}（覆盖值优先，
     * 无覆盖回落 properties 静态默认），避免"管理端热开后 S5 生效、S1 不生效"的开关语义分裂。
     * configService 为空（兼容旧构造/单测）时回落 properties。</p>
     */
    public boolean isCapabilityFloorEnabled() {
        return configService != null
                ? configService.getBool(SavingsConfigKeys.CAPABILITY_FLOOR_ENABLED.fullKey())
                : properties.isCapabilityFloorEnabled();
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
        return applyPriceWeights(model, instances, null);
    }

    /**
     * T1 能力下限（v2.1）：价格调权之后叠加能力压权——能力不满足的成员权重放大系数强制置 1
     * （只降不升，保留最小可用性）。开关关/floor 为空/画像服务缺失时逐元素等同 2 参行为。
     */
    public List<ModelRouterProperties.ModelInstance> applyPriceWeights(
            final String model, final List<ModelRouterProperties.ModelInstance> instances,
            final CapabilityFloorContext floor) {
        final List<ModelRouterProperties.ModelInstance> priced = doApplyPriceWeights(model, instances);
        if (floor == null || floor.isEmpty() || !isCapabilityFloorEnabled()
                || profileServiceProvider == null) {
            return priced;
        }
        final ModelCapabilityProfileService profileService = profileServiceProvider.getIfAvailable();
        if (profileService == null) {
            return priced;
        }
        // 能力不满足的成员：把价格放大系数压回 1（以基线 weight 为上限），满足的成员保留价格调权结果
        final List<ModelRouterProperties.ModelInstance> adjusted = new ArrayList<>(priced.size());
        for (int i = 0; i < priced.size(); i++) {
            final ModelRouterProperties.ModelInstance pricedInst = priced.get(i);
            final ModelRouterProperties.ModelInstance base = instances.get(i);
            final String instanceName = InstanceKeys.resolve(pricedInst);
            final ModelCapabilityProfile profile = profileService.findByModelName(instanceName).orElse(null);
            if (profile != null && !meetsFloor(profile, floor) && pricedInst.getWeight() > base.getWeight()) {
                final ModelRouterProperties.ModelInstance copy = pricedInst.copy();
                copy.setWeight(base.getWeight());
                adjusted.add(copy);
            } else {
                adjusted.add(pricedInst);
            }
        }
        return adjusted;
    }

    /**
     * 档位表（先松后紧）：high→任务维度≥mid；mid→有已知维度≥mid；low/unknown→不限制.
     *
     * <p><b>B2 修复</b>：unknown（含 null）按方案 §8 "unknown ≠ false" 处理——未知维度既不能
     * 当作"能力不足"去压权/拒写，也不参与"达标"判定：high 档目标维 unknown 直接放行；mid 档
     * 四维全 unknown 放行，只有"存在已知维度且全为 low"才拦截。避免 embedding 类画像（3/4 维
     * unknown）触发 S5 大面积拒改写与 S1 误压权。</p>
     */
    public static boolean meetsFloor(final ModelCapabilityProfile profile, final CapabilityFloorContext floor) {
        final String level = floor.complexityLevel() == null ? "" : floor.complexityLevel().toLowerCase();
        if ("high".equals(level)) {
            final String task = floor.taskType() == null ? "reasoning" : floor.taskType().toLowerCase();
            final String dim = "code".equals(task) ? "code" : "reasoning";
            final String value = strength(profile, dim);
            if (isUnknown(value)) {
                return true; // unknown ≠ false：维度未标注不惩罚
            }
            return rank(value) >= 2; // ≥mid
        }
        if ("mid".equals(level)) {
            boolean anyKnown = false;
            for (final String dim : new String[]{"code", "chinese", "math", "reasoning"}) {
                final String value = strength(profile, dim);
                if (isUnknown(value)) {
                    continue;
                }
                anyKnown = true;
                if (rank(value) > 1) { // ≥mid
                    return true;
                }
            }
            return !anyKnown; // 全 unknown → 放行；有已知维度但全 low → 拦截
        }
        return true;
    }

    /** unknown / null 均为"未标注"（方案 §8：未知不等于能力不足）。 */
    private static boolean isUnknown(final String level) {
        return level == null || ModelCapabilityProfile.UNKNOWN.equalsIgnoreCase(level);
    }

    private static String strength(final ModelCapabilityProfile profile, final String dimension) {
        final ModelCapabilityProfile.Strengths s = profile.getStrengths();
        if (s == null) {
            return ModelCapabilityProfile.UNKNOWN;
        }
        return switch (dimension) {
            case "code" -> s.getCode();
            case "chinese" -> s.getChinese();
            case "math" -> s.getMath();
            default -> s.getReasoning();
        };
    }

    private static int rank(final String level) {
        if (level == null) {
            return 0;
        }
        return switch (level.toLowerCase()) {
            case ModelCapabilityProfile.HIGH -> 3;
            case ModelCapabilityProfile.MID -> 2;
            case ModelCapabilityProfile.LOW -> 1;
            default -> 0;
        };
    }

    /** 纯价格调权主体（2 参与 3 参共用）：开关关/无价/依赖缺失时逐元素原样返回。 */
    private List<ModelRouterProperties.ModelInstance> doApplyPriceWeights(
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
