/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.capability;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * H2 模型菜单价格标签与性价比推荐（T2.6）.
 *
 * <p>给模型菜单画像附加两个展示字段：单价（社区版 N/A）、性价比评分。核心原则是
 * <b>「成本正比延迟」而非纯单价</b>——便宜但慢的模型未必划算，性价比按
 * {@code 1 / (归一化单价 × 归一化延迟)} 计算：两个维度都有才参与推荐，缺一标 N/A。
 * 默认推荐「够用档」中单价最低者（不盲目推最强模型）。</p>
 *
 * <p>价格来自企业版 {@link PriceResolver}（社区版空实现 → N/A），延迟来自
 * {@link ModelCapabilityProfile#getLatency()}（low=1 / mid=2 / high=3）。开关
 * {@code price-tag.enabled} 为 C 类（默认 false），关闭时装饰返回原画像、推荐为空。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ModelMenuPriceDecorator {

    /** 社区版无价时的展示串。 */
    public static final String NA = "N/A";

    private final ObjectProvider<PriceResolver> priceResolverProvider;
    private final SavingsProperties properties;

    public ModelMenuPriceDecorator(final ObjectProvider<PriceResolver> priceResolverProvider,
                                   final SavingsProperties properties) {
        this.priceResolverProvider = priceResolverProvider;
        this.properties = properties;
    }

    /** 开关是否启用。 */
    public boolean isEnabled() {
        return properties.isPriceTagEnabled();
    }

    /**
     * 装饰单个画像（纯函数式取价；不改入参）.
     *
     * @param profile 模型画像
     * @return 价格标签（含单价串与性价比分）
     */
    public PriceTag decorate(final ModelCapabilityProfile profile) {
        if (profile == null) {
            return new PriceTag(NA, NA, null);
        }
        final Optional<BigDecimal> unitPrice = resolveUnitPrice(profile.getCanonicalId() != null
                ? profile.getCanonicalId() : profile.getModelId());
        if (unitPrice.isEmpty()) {
            return new PriceTag(NA, NA, null);  // 社区版：未定价标 N/A，绝不标 ¥0
        }
        final BigDecimal latency = latencyFactor(profile.getLatency());
        if (latency == null || unitPrice.get().compareTo(BigDecimal.ZERO) <= 0) {
            return new PriceTag(unitPrice.get().toPlainString(), NA, null);
        }
        final BigDecimal score = BigDecimal.ONE.divide(unitPrice.get().multiply(latency),
                2, java.math.RoundingMode.HALF_UP);
        return new PriceTag(unitPrice.get().toPlainString(), "score=" + score.toPlainString(), score);
    }

    /**
     * 推荐排序：按性价比分降序（成本正比延迟），非纯单价；无分项标 N/A。
     *
     * @param profiles 画像列表
     * @return 排序后的画像（新列表，不改入参）
     */
    public List<ModelCapabilityProfile> recommend(final List<ModelCapabilityProfile> profiles) {
        if (profiles == null || profiles.isEmpty()) {
            return List.of();
        }
        final List<ModelCapabilityProfile> sorted = new ArrayList<>(profiles);
        sorted.sort(Comparator.comparing(
                (ModelCapabilityProfile p) -> Optional.ofNullable(decorate(p).score()).orElse(BigDecimal.ZERO)
        ).reversed());
        return sorted;
    }

    /** 取价（企业版 SPI；社区版空 → empty）。 */
    private Optional<BigDecimal> resolveUnitPrice(final String model) {
        if (!isEnabled() || model == null || model.isBlank()) {
            return Optional.empty();
        }
        final PriceResolver resolver = priceResolverProvider != null
                ? priceResolverProvider.getIfAvailable() : null;
        if (resolver == null) {
            return Optional.empty();
        }
        try {
            return resolver.resolve(model).map(PriceQuote::priceInput);
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /** 延迟档位 → 数值因子：low=1 / mid=2 / high=3 / 未知=null。 */
    static BigDecimal latencyFactor(final String latency) {
        if (latency == null) {
            return null;
        }
        return switch (latency.trim().toLowerCase()) {
            case ModelCapabilityProfile.LOW -> BigDecimal.ONE;
            case ModelCapabilityProfile.MID -> BigDecimal.valueOf(2);
            case ModelCapabilityProfile.HIGH -> BigDecimal.valueOf(3);
            default -> null;
        };
    }

    /** 价格标签：单价展示串、性价比展示串、可排序分值（N/A 为 null）。 */
    public record PriceTag(String unitPrice, String valueForMoney, BigDecimal score) {
    }
}
