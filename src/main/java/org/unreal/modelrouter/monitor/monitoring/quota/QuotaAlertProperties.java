/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.quota;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 配额告警配置面（OSS-配额告警闭环 QA-2，{@code trunkline.quota.alerts.*}）。
 *
 * <p>照 {@code SecurityAlertProperties} 模式：本类是配额告警唯一配置面，开关由
 * {@link QuotaAlertScheduler} 的 {@code @ConditionalOnProperty} 消费。</p>
 *
 * @author Trunkline Team
 */
@Data
@Component
@ConfigurationProperties(prefix = "trunkline.quota.alerts")
public class QuotaAlertProperties {

    /** 总开关。默认 false（灰度）：上线即可能对存量已达阈值对象集中冒告警，验证一轮后再开。 */
    private boolean enabled = false;

    /** 扫描周期（毫秒），默认 5 分钟。 */
    private long scanIntervalMs = 300_000L;

    /** 同 dedupKey 冷却时间（分钟），默认 60 分钟。 */
    private int cooldownMinutes = 60;

    /** RESOLVED 后是否抑制本窗口周期的重复告警，默认 true。 */
    private boolean resolvedSuppressSamePeriod = true;

    /** 预测告警提前量（小时），QA-3 用，默认 24 小时。 */
    private int forecastHorizonHours = 24;
}
