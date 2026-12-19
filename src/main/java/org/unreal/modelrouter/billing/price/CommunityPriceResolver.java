/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import org.unreal.modelrouter.persistence.store.OssModelPriceStore;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * 社区版价格解析器（开源默认实现，O2「价格可演进」SPI 兜底）。
 *
 * <p>v0.3.0 基础价下沉：从恒空改为读 {@link OssModelPriceStore} 的 OSS 基础价表，
 * 落库时把单价固化进 {@code token_usage} 快照。仍不引入 FREE 语义
 * ——未定价（含双 0）一律 {@link Optional#empty()} → {@code priceMissing=true}。</p>
 *
 * <p>缓存命中走 {@link #resolvePricing} 的 weighted effective 输入价，公式、6 位 HALF_UP
 * 与 version 指纹 {@code #C<cache>@<cacheUnit>} 与企业 {@code FlatPriceResolver.flatWithCache}
 * 逐字对齐。表不可读 / 行不可用一律 fail-soft 返回 empty，绝不阻断计量主流程。</p>
 *
 * <p><b>R31（D1 连锁）</b>：无参构造保留（store=null），四个入口全部 null-guard 恒 empty/false，
 * 杜绝存量单测 / 无 store 装配时 NPE 打穿计量链。</p>
 *
 * <p>本类本身不带 {@code @Component}：其 Bean 由
 * {@code TrunklineEnterpriseAutoConfiguration.communityPriceResolver()} 以
 * {@code @ConditionalOnMissingBean(PriceResolver.class)} 注册——与企业版
 * {@code EnterpriseAutoConfiguration.flatPriceResolver()}（{@code @AutoConfiguration(before=...)}
 * 先注册）构成「classpath 有企业版 jar 且 billing 功能位开启 → 覆盖默认实现」的确定覆盖链。</p>
 *
 * @author Trunkline Team
 */
public final class CommunityPriceResolver implements PriceResolver {

    /** OSS 基础价版本标识（未命中缓存时快照的 price_version）。 */
    public static final String VERSION_OSS_FLAT = "oss-flat";

    private final OssModelPriceStore store;

    /** 兼容存量单测的直接 new（store=null → 四入口恒 empty/false）。 */
    public CommunityPriceResolver() {
        this(null);
    }

    public CommunityPriceResolver(final OssModelPriceStore store) {
        this.store = store;
    }

    @Override
    public Optional<PriceQuote> resolve(final String modelName) {
        final OssModelPriceStore.PriceRow row = findPricedRow(modelName);
        return row == null ? Optional.empty()
                : Optional.of(new PriceQuote(row.priceInput(), row.priceOutput(), VERSION_OSS_FLAT));
    }

    @Override
    public Optional<PricingResult> resolvePricing(final PricingContext ctx,
                                                  final long promptTokens,
                                                  final long completionTokens,
                                                  final long cachedTokens) {
        final OssModelPriceStore.PriceRow row = findPricedRow(ctx == null ? null : ctx.modelName());
        if (row == null) {
            return Optional.empty();
        }
        final BigDecimal p = row.priceInput();
        final BigDecimal o = row.priceOutput();
        // 缓存价未配 → 回落普通输入价（与企业 flatWithCache 同口径）
        final BigDecimal c = row.priceCache() == null ? p : row.priceCache();
        final long cache = promptTokens > 0 && cachedTokens > 0
                ? Math.min(cachedTokens, promptTokens) : 0L;
        final BigDecimal effective = cache == 0 ? p : BigDecimal.valueOf(promptTokens - cache).multiply(p)
                .add(BigDecimal.valueOf(cache).multiply(c))
                .divide(BigDecimal.valueOf(promptTokens), 6, RoundingMode.HALF_UP);
        final String version = cache == 0
                ? VERSION_OSS_FLAT : VERSION_OSS_FLAT + "#C" + cache + "@" + c.toPlainString();
        final PriceDetail detail = new PriceDetail("FLAT",
                BigDecimal.valueOf(promptTokens - cache).multiply(p).toPlainString(),
                BigDecimal.valueOf(cache).multiply(c).toPlainString(),
                BigDecimal.valueOf(promptTokens).multiply(effective)
                        .add(BigDecimal.valueOf(completionTokens).multiply(o))
                        .divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP).toPlainString(),
                effective.toPlainString(), cache, c.toPlainString(), p.toPlainString());
        return Optional.of(new PricingResult(new PriceQuote(effective, o, version), detail));
    }

    @Override
    public Optional<PriceQuote> resolveWithBusinessContext(final PricingContext ctx,
                                                           final long promptTokens,
                                                           final long completionTokens,
                                                           final long cachedTokens) {
        return resolvePricing(ctx, promptTokens, completionTokens, cachedTokens)
                .map(PricingResult::quote);
    }

    @Override
    public boolean hasAnyPrice() {
        return store != null && store.hasAnyPrice();
    }

    /** 取可定价行：store 空 / 模型名空 / 停用 / 半价 / 双 0（无 FREE）→ null。 */
    private OssModelPriceStore.PriceRow findPricedRow(final String modelName) {
        if (store == null || modelName == null || modelName.isBlank()) {
            return null;
        }
        final OssModelPriceStore.PriceRow row;
        try {
            row = store.find(modelName.trim()).orElse(null);
        } catch (final RuntimeException e) {
            // 表不可读 fail-soft：绝不阻断计量主流程（Store 自身已捕获，此处兜住插件化 Store）
            return null;
        }
        if (row == null || !row.enabled() || !row.fullyPriced()) {
            return null;
        }
        // D2：OSS 不引入 FREE，双 0 不表达免费，按未定价处理
        if (row.priceInput().signum() == 0 && row.priceOutput().signum() == 0) {
            return null;
        }
        return row;
    }
}
