/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * OSS 基础价表行（V21）：模型名 → 输入/输出/缓存三价，¥/千 token、6 位小数。
 *
 * <p>与企业 {@code enterprise_model_price} 物理隔离：企业版 billing=true 时本表为空表、
 * 不参与任何取价链；社区版由 {@code OssModelPriceStore} 读写，落库时固化进
 * {@code token_usage} 快照列。</p>
 *
 * <p>时间戳列 nullable、无默认值，由 Store 在 insert/upsert 时手动 set
 * （与 {@link RuntimeConfigEntity} 同构），不使用 JPA 注解依赖。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@TenantShared(reason = "OSS 基础价表全局单租户共享，价格不按租户隔离")
@Table(name = "oss_model_price")
public class OssModelPriceEntity {

    /** 计价键：instance_name 回落 model_name。 */
    @Id
    @Column(name = "model_name", length = 255, nullable = false)
    private String modelName;

    /** 服务类型（可空，catalog 元信息）。 */
    @Column(name = "service_type", length = 64)
    private String serviceType;

    /** 未命中缓存的输入单价（¥/千 token，6 位小数）。 */
    @Column(name = "price_input", precision = 18, scale = 6)
    private BigDecimal priceInput;

    /** 输出单价（¥/千 token，6 位小数）。 */
    @Column(name = "price_output", precision = 18, scale = 6)
    private BigDecimal priceOutput;

    /** 命中缓存的输入单价（¥/千 token，6 位小数）；NULL 时回落 price_input。 */
    @Column(name = "price_cache", precision = 18, scale = 6)
    private BigDecimal priceCache;

    /** 币种槽位，本期恒 CNY。 */
    @Builder.Default
    @Column(name = "currency", length = 8, nullable = false)
    private String currency = "CNY";

    /** 是否启用；停用行不参与取价与 hasAnyPrice 判定。 */
    @Builder.Default
    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    /** 备注。 */
    @Column(name = "description", length = 512)
    private String description;

    /** 创建时间（Store 手动 set）。 */
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    /** 最后更新时间（Store 手动 set）。 */
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
