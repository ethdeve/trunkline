/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.config.core;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * OSS 基础价启动导入配置（V21）：{@code trunkline.pricing.models[*]}。
 *
 * <p>单位统一为 ¥/千 token（与 {@code PriceQuote} / 价表列一致），配置键用
 * {@code *PerUnit} 命名避免与 JAiRouter 每百万口径混淆。本属性类在
 * {@code @ConfigurationPropertiesScan("org.unreal.modelrouter.config")} 覆盖范围内。</p>
 *
 * @author Trunkline Team
 */
@Data
@Component
@ConfigurationProperties(prefix = "trunkline.pricing")
public class OssPricingProperties {

    /** 启动时导入的模型价列表（默认空，不导入）。 */
    private List<ModelPrice> models = new ArrayList<>();

    /** 单条模型价配置。 */
    @Data
    public static class ModelPrice {
        /** 计价键（instance_name 回落 model_name）。 */
        private String modelName;
        /** 服务类型（可空，仅 catalog 元信息）。 */
        private String serviceType;
        /** 未命中缓存输入单价（¥/千 token）。 */
        private BigDecimal inputPerUnit;
        /** 输出单价（¥/千 token）。 */
        private BigDecimal outputPerUnit;
        /** 命中缓存输入单价（¥/千 token，可空 → 回落 inputPerUnit）。 */
        private BigDecimal cachePerUnit;
        /** 备注。 */
        private String description;
    }
}
