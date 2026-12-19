/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * OSS 单价目录条目（V21，字段与企业 {@code ModelPriceCatalogItemDTO} 逐字段对齐）。
 *
 * <p>一行 = 一个已接入的厂商模型实例名；价格字段未配置时显式返回 0
 * （前端 {@code fromInternal(undefined)=0}，不留 undefined）。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public final class OssModelPriceCatalogItemDTO {

    /** 条目种类：PROVIDER_MODEL。 */
    public static final String KIND_PROVIDER_MODEL = "PROVIDER_MODEL";

    private String modelName;
    private String kind;
    private String providerName;
    private String serviceType;
    private Long instanceId;
    private Boolean circuitBreakerEnabled;
    private Boolean rateLimitEnabled;
    private Boolean hasPrice;
    private BigDecimal priceInput;
    private BigDecimal priceOutput;
    private BigDecimal priceCache;
    private String currency;
    private String pricingState;
    private Boolean enabled;
    private String description;
}
