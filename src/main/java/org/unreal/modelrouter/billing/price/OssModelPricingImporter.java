/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.OssPricingProperties;
import org.unreal.modelrouter.persistence.store.OssModelPriceStore;

/**
 * OSS 基础价启动导入（V21）：读 {@code trunkline.pricing.models} 写入 OSS 价表。
 *
 * <p>参照 JAiRouter {@code ModelPricingImporter} 与 {@code RuntimeConfigStore} 启动加载范式：
 * 逐条 try/catch，单条失败只跳过并 warn，不阻断启动；幂等由主键保证（重复启动同键覆盖）。</p>
 *
 * <p><b>企业版退位（R9）</b>：{@code billing=true} 时整个组件不注册，避免往企业版根本不读的
 * {@code oss_model_price} 静默写价造成「配了价却不生效」的错觉。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "trunkline.license.feature", name = "billing",
        havingValue = "false", matchIfMissing = true)
public class OssModelPricingImporter {

    private final OssModelPriceStore store;
    private final OssPricingProperties properties;

    public OssModelPricingImporter(final OssModelPriceStore store, final OssPricingProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    /** 启动后导入；配置为空时零开销。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        importPrices();
    }

    /** 供单测与手动重放调用：逐条 try/catch，返回成功导入条数。 */
    public int importPrices() {
        final java.util.List<OssPricingProperties.ModelPrice> models = properties.getModels();
        if (models == null || models.isEmpty()) {
            return 0;
        }
        int imported = 0;
        for (final OssPricingProperties.ModelPrice model : models) {
            if (model == null || model.getModelName() == null || model.getModelName().isBlank()) {
                log.warn("OSS 基础价导入跳过：modelName 为空");
                continue;
            }
            try {
                store.upsert(new OssModelPriceStore.Upsert(model.getModelName(), model.getServiceType(),
                        model.getInputPerUnit(), model.getOutputPerUnit(), model.getCachePerUnit(),
                        "CNY", true, model.getDescription()));
                imported++;
            } catch (final RuntimeException e) {
                // 单条失败只跳过，绝不阻断启动（与 JAiRouter 一致）
                log.warn("OSS 基础价导入跳过 model={}: {}", model.getModelName(), e.toString());
            }
        }
        if (imported > 0) {
            store.invalidateAll();
        }
        log.info("OSS 基础价导入完成：成功 {} / 配置 {} 条", imported, models.size());
        return imported;
    }
}
