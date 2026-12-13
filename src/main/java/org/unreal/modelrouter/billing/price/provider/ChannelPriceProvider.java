/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price.provider;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 渠道单价 SPI（S1 渠道比价路由，T4.1）.
 *
 * <p>对企业版价表按 {@code (model, provider)} 查单价，用于同模型多渠道的软权重排序。
 * 本 SPI <b>不改变</b> {@link org.unreal.modelrouter.billing.price.PriceResolver} /
 * {@code PriceQuote}（不变量 2：计价口径冻结）；它只提供路由侧的渠道参考价。
 * 无价时返回 empty，路由回落现状权重（健康/延迟硬约束不变）。</p>
 *
 * <p>社区版默认空实现 {@code CommunityChannelPriceProvider}（恒 empty），
 * 企业版注入 KMS/价表-backed 实现后自动覆盖。</p>
 *
 * @author Trunkline Team
 */
public interface ChannelPriceProvider {

    /**
     * 查某模型在某渠道的输入单价（¥/千 token）。
     *
     * @param model    模型名
     * @param provider 渠道标识（实例别名 / 厂商 / provider tag）
     * @return 单价；无价 empty
     */
    Optional<BigDecimal> resolve(String model, String provider);
}
