/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.util.Locale;

/**
 * G4 异常流量分级处置路由（T2.1）.
 *
 * <p>消费 {@link AnomalySignal} 并按模式处置：</p>
 * <ul>
 *   <li>{@code detect}（含旧值 {@code RULE}）：<b>只记审计不拦截</b>——异常流量照常放行；</li>
 *   <li>{@code enforce}：<b>分级处置</b>——先限速观察（SOFT_LIMIT），确认持续异常再熔断
 *       （HARD_LIMIT）；两级都<b>不直接阻断</b>请求（软治理口径，本卡不引入硬拦截）；</li>
 *   <li>白名单归属方：直放、无审计（学习期）。</li>
 * </ul>
 *
 * <p><b>配置键无新增</b>：模式读 B 类 {@code governance.anomaly.mode}（C0 默认 RULE，
 * 兼容 detect/enforce 两种取值，不改默认值避免动 45 键基线）；白名单读
 * {@code governance.anomaly.whitelist.*} 键族；开关读 C 类
 * {@code governance.anomaly-detection.enabled}（默认 false）。</p>
 *
 * <p><b>审计偏离</b>：{@code ANOMALY_TRAFFIC} / {@code MODEL_FINGERPRINT_MISMATCH} 均不在
 * AuditEventType 31 项可落库枚举，复用 {@code SYSTEM_MAINTENANCE} + action 标注
 * （同 C0/T1.1/T1.3 策略，不碰 V1 baseline 与哈希链）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class AnomalyActionRouter {

    /** 异常流量审计动作标注。 */
    public static final String ACTION_ANOMALY_TRAFFIC = "ANOMALY_TRAFFIC";
    /** 模型指纹不一致审计动作标注（G6 共用）。 */
    public static final String ACTION_MODEL_FINGERPRINT_MISMATCH = "MODEL_FINGERPRINT_MISMATCH";

    private static final String MODE_ENFORCE = "ENFORCE";

    private final SavingsProperties properties;
    private final SavingsConfigService configService;
    private final ObjectProvider<SecurityAuditService> auditProvider;

    public AnomalyActionRouter(final SavingsProperties properties,
                               final SavingsConfigService configService,
                               final ObjectProvider<SecurityAuditService> auditProvider) {
        this.properties = properties;
        this.configService = configService;
        this.auditProvider = auditProvider;
    }

    /**
     * 是否启用异常检测（C 类冷生效开关，直读 properties——同 TaskAttributionFilter 惯例）.
     *
     * @return true 启用
     */
    public boolean isEnabled() {
        return properties.isAnomalyDetectionEnabled();
    }

    /**
     * 判定归属方是否命中白名单（学习期直放）.
     *
     * <p>白名单键族 {@code governance.anomaly.whitelist.*} 由 SavingsConfigService 覆盖值提供；
     * 本方法尝试 {@code ...whitelist.{owner}} 与通配 {@code ...whitelist.*} 两形态，
     * 任一非空即视为命中。无覆盖 / 读取异常一律返回 false（不误放行）。</p>
     *
     * @param owner 归属方标识（taskId / businessLine / 租户）
     * @return true 命中白名单
     */
    public boolean isWhitelisted(final String owner) {
        if (owner == null || owner.isBlank()) {
            return false;
        }
        try {
            final String base = SavingsConfigKeys.ANOMALY_WHITELIST.fullKey();
            final String prefix = base.substring(0, base.length() - 1);
            return present(configService.get(prefix + owner.trim()))
                    || present(configService.get(prefix + "*"));
        } catch (final RuntimeException e) {
            log.debug("G4 白名单读取失败（不误放行）: {}", e.toString());
            return false;
        }
    }

    private static boolean present(final Object value) {
        if (value == null) {
            return false;
        }
        final String text = value.toString().trim();
        return !text.isEmpty() && !"false".equalsIgnoreCase(text);
    }

    /**
     * 处置一个异常信号.
     *
     * @param signal    异常信号
     * @param owner     归属方标识（审计标签；可为 null）
     * @return 处置等级：NONE（放行无动作）/ OBSERVE（放行+审计）/ SOFT_LIMIT（限速观察）
     *         / HARD_LIMIT（确认熔断）——后两者在本卡均不阻断请求
     */
    public Decision route(final AnomalySignal signal, final String owner) {
        if (signal == null || !signal.anomaly() || !isEnabled()) {
            return Decision.NONE;
        }
        if (isWhitelisted(owner)) {
            return Decision.NONE;
        }
        auditAnomaly(signal, owner);
        final String mode = configService.getEnum(SavingsConfigKeys.ANOMALY_MODE.fullKey());
        if (mode == null || !MODE_ENFORCE.equals(mode.toUpperCase(Locale.ROOT))) {
            return Decision.OBSERVE; // detect / RULE / 未知值一律只观察
        }
        // enforce: 先限速观察，确认持续异常再熔断（阈值 2 倍为确认线）——均不直接阻断
        return signal.observed() >= signal.threshold() * 2 ? Decision.HARD_LIMIT : Decision.SOFT_LIMIT;
    }

    /** 处置等级（软治理：任何等级都不阻断请求）。 */
    public enum Decision {
        NONE,
        OBSERVE,
        SOFT_LIMIT,
        HARD_LIMIT
    }

    private void auditAnomaly(final AnomalySignal signal, final String owner) {
        try {
            final SecurityAuditService audit = auditProvider != null
                    ? auditProvider.getIfAvailable() : null;
            if (audit == null) {
                return;
            }
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(ACTION_ANOMALY_TRAFFIC)
                    .resource("anomaly-detection")
                    .details("ANOMALY_TRAFFIC dim=" + signal.dimension() + " pattern=" + signal.pattern()
                            + " observed=" + signal.observed() + " threshold=" + signal.threshold()
                            + " window=" + signal.windowSeconds() + "s owner=" + owner
                            + "（异常流量分级处置，detect 只审计、enforce 限速→熔断，均不直接阻断）")
                    .success(true)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> log.info("G4 异常流量已审计: {} {} observed={}",
                            signal.dimension(), signal.pattern(), signal.observed()),
                    e -> log.warn("ANOMALY_TRAFFIC 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.warn("发送 ANOMALY_TRAFFIC 审计异常: {}", e.toString());
        }
    }
}
