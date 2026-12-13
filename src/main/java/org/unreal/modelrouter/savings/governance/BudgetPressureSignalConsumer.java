/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.util.List;

/**
 * G2 软预算降档联动（T4.5）——消费真实配额告警信号触发降档.
 *
 * <p><b>两层阈值勿混</b>：告警侧 {@code QuotaAlertEvaluator} 的 target.threshold（&lt;=0 或
 * &gt;=1 即禁用告警，无"默认 0.8"）决定"是否产生告警"；本消费者用 B 类
 * {@code budget.threshold-percent}（默认 95，0~100 百分数）决定"是否降档"。
 * 验收①"usedPercent=80 产生告警但不降档"的前提是告警 target 显式配 threshold=0.8；
 * 本类只消费已产生的信号，不重算告警。</p>
 *
 * <p>降档条件：metric=TOKENS 且 usedPercent≥thresholdPercent 或 critical=true（验收①④）。
 * 核心业务白名单（按 targetId/tenant 匹配）永不降档（验收②）。命中后返回 SHIFT_DOWN，
 * 由调用方走 S5 规则引擎 BUDGET_PRESSURE_SIGNAL 条件 → 低成本档，且强制过 S4 守卫（验收③）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class BudgetPressureSignalConsumer {

    /** 降档判定。 */
    public enum Decision {
        NONE, SHIFT_DOWN
    }

    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public BudgetPressureSignalConsumer(final SavingsConfigService configService,
                                        final SavingsProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    /** C 类总开关：复用 health-first.enabled 无独立键时按 budget 阈值 &gt;0 视为启用。 */
    public boolean isEnabled() {
        return thresholdPercent() > 0;
    }

    /**
     * 是否降档（纯函数，可单测）.
     *
     * @param signal         真实告警信号
     * @param thresholdPercent 降档触发线（0~100 百分数）
     * @param coreWhitelist  核心业务白名单（targetId 精确匹配；null 视为空）
     * @return 判定
     */
    public static Decision decide(final QuotaAlertSignal signal, final int thresholdPercent,
                                  final List<String> coreWhitelist) {
        if (signal == null) {
            return Decision.NONE;
        }
        if (coreWhitelist != null && coreWhitelist.contains(signal.targetId())) {
            return Decision.NONE;  // 核心业务永不降档
        }
        if (!"TOKENS".equalsIgnoreCase(signal.metric())) {
            return Decision.NONE;  // metric=REQUESTS 不触发 token 降档
        }
        final int effective = thresholdPercent > 0 ? thresholdPercent : 95;
        if (signal.critical() || signal.usedPercent() >= effective) {
            return Decision.SHIFT_DOWN;
        }
        return Decision.NONE;
    }

    /** 带配置的判定入口：白名单由调用方（企业版策略源）传入，OSS 不新增配置键。 */
    public Decision evaluate(final QuotaAlertSignal signal, final List<String> coreWhitelist) {
        if (!isEnabled()) {
            return Decision.NONE;
        }
        return decide(signal, thresholdPercent(), coreWhitelist);
    }

    /** 读 B 类阈值百分比（默认 95）。 */
    public int thresholdPercent() {
        return configService.getInt(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey());
    }
}
