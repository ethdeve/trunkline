/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.attribution;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * S8 省钱归因服务（T4.10）——按实际发生口径计算节省额（含 SwitchPenalty 摊销）.
 *
 * <p>金额项由企业版 {@link SavingCalculator} 注入（TIME/TIERED 取价随价表版本），OSS 侧
 * 无价恒返回"待定价"（金额 null，社区版金额列标 N/A 而非 ¥0）。本服务做三件纯函数事：
 * ① 判定快照是否足以计算（验收①）；② 失败重试损耗计入——重试的成本从节省里扣
 * （{@code baselineCost - actualCost - switchPenalty - retryLoss}）；③ 社区版展示口径判定
 * （验收③：金额标"待定价"、无 ¥0）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class SavingAttributionService {

    /** 社区版金额展示串。 */
    public static final String PENDING_PRICING = "待定价";

    private final ObjectProvider<SavingCalculator> calculatorProvider;
    private final SavingsProperties properties;
    private final Environment environment;

    /** 供无 Spring 装配的单测使用（Environment 为空时回落 properties 字段）。 */
    public SavingAttributionService(final ObjectProvider<SavingCalculator> calculatorProvider,
                                    final SavingsProperties properties) {
        this(calculatorProvider, properties, null);
    }

    @Autowired
    public SavingAttributionService(final ObjectProvider<SavingCalculator> calculatorProvider,
                                    final SavingsProperties properties,
                                    final Environment environment) {
        this.calculatorProvider = calculatorProvider;
        this.properties = properties;
        this.environment = environment;
    }

    /**
     * C 类开关（冷生效）。
     *
     * <p><b>必须以 {@link SavingsConfigKeys} 为唯一真源</b>：{@code properties.savingAttributionEnabled}
     * 的 relaxed binding 路径是 {@code trunkline.savings.saving-attribution-enabled}，与登记键
     * {@code trunkline.savings.governance.saving-attribution.enabled} 不同——只读 properties 会让
     * 按登记键写在 yml / 启动参数里的开关永远不生效（2026-12-14 实测发现）。因此优先按 fullKey
     * 从 Environment 读，回落 properties 仅用于单测与老配置兼容。</p>
     */
    public boolean isEnabled() {
        if (environment != null) {
            final Boolean configured = environment.getProperty(
                    SavingsConfigKeys.SAVING_ATTRIBUTION_ENABLED.fullKey(), Boolean.class);
            if (configured != null) {
                return configured;
            }
        }
        return properties.isSavingAttributionEnabled();
    }

    /**
     * 计算净节省（含 SwitchPenalty 与失败重试损耗；纯函数）.
     *
     * @param baseline 基线成本
     * @param actual   实际成本
     * @param penalty  换模型惩罚（SwitchPenalty 摊销）
     * @param retryLoss 失败重试损耗（每次重试的浪费成本）
     * @return 净节省（正数=省钱）；任一为 null 返回 empty（待定价）
     */
    public static Optional<BigDecimal> netSaving(final BigDecimal baseline, final BigDecimal actual,
                                                 final BigDecimal penalty, final BigDecimal retryLoss) {
        if (baseline == null || actual == null) {
            return Optional.empty();  // 未定价 ≠ ¥0
        }
        final BigDecimal p = penalty == null ? BigDecimal.ZERO : penalty;
        final BigDecimal r = retryLoss == null ? BigDecimal.ZERO : retryLoss;
        return Optional.of(baseline.subtract(actual).subtract(p).subtract(r));
    }

    /** 失败重试损耗：retryCount × 单次实际成本（近似：重试按实际成本重复计费）。 */
    public static BigDecimal retryLoss(final int retryCount, final BigDecimal actualCost) {
        if (retryCount <= 0 || actualCost == null) {
            return BigDecimal.ZERO;
        }
        return actualCost.multiply(BigDecimal.valueOf(retryCount));
    }

    /** 展示金额：社区版/无价→"待定价"；有价→金额串（绝不 ¥0 冒充未定价）。 */
    public String displayAmount(final BigDecimal amount) {
        if (!isEnabled() || amount == null) {
            return PENDING_PRICING;
        }
        return "¥" + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /** 企业版取价：有 SavingCalculator 时用其口径，否则 empty。 */
    public Optional<BigDecimal> computeWithCalculator(final UsageSnapshot snapshot) {
        if (!isEnabled()) {
            return Optional.empty();
        }
        final SavingCalculator calculator = calculatorProvider != null
                ? calculatorProvider.getIfAvailable() : null;
        if (calculator == null) {
            return Optional.empty();
        }
        try {
            return calculator.compute(snapshot);
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }
}
