/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * OSS 厂商模型单价 DTO（V21，字段与企业 {@code ModelPriceDTO} 逐字段对齐）。
 *
 * <p>JSON 形状必须与企业版一致：前端 {@code providerPrice.ts} 共用一套契约，
 * OSS 接管 {@code /api/config/prices} 后前端零 DTO 改动。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public final class OssModelPriceDTO {

    private Long id;

    /** 厂商模型名（= service_instance.instance_name）。 */
    private String modelName;

    /** 服务分类。 */
    private String serviceType;

    /** 是否启用。 */
    private Boolean enabled;

    /** 说明。 */
    private String description;

    /** 输入单价（¥/千 token）。 */
    private BigDecimal priceInput;

    /** 输出单价（¥/千 token）。 */
    private BigDecimal priceOutput;

    /** 缓存单价（¥/千 token），未配置为 0。 */
    private BigDecimal priceCache;

    /** 币种（默认 CNY）。 */
    private String currency;

    /** 定价状态：UNPRICED / PRICED（OSS v1 不引入 FREE，D2）。 */
    private String pricingState;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
