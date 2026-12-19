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
 * OSS 厂商模型单价写入请求（V21，字段与企业 {@code ModelPriceUpsertRequest} 对齐）。
 *
 * <p>¥/千 token；{@code pricingState} 可选，OSS v1 不引入 FREE（D2），双 0 按未定价处理。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public final class OssModelPriceUpsertRequest {

    private String serviceType;
    private BigDecimal priceInput;
    private BigDecimal priceOutput;
    private BigDecimal priceCache;
    private String currency;
    private Boolean enabled;
    private String description;
    private String pricingState;
}
