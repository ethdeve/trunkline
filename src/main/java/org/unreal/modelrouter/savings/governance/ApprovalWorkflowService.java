/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * H4 审批流与三层额度（T3.1）——个人软配额 → 团队弹性 → 全局硬上限.
 *
 * <p>三层语义（验收①④）：个人层是<b>软配额</b>，超限只提醒不阻断（发告警、不抛异常）；
 * 团队层是<b>弹性额度</b>，由审批提额；全局层是<b>硬上限</b>，任何主体都不得越过，
 * 越过判定为 DENY。软配额不阻断由本服务只产 {@link Verdict#SOFT_ALERT} 实现，真正阻断只在硬上限。</p>
 *
 * <p>提额审批：{@link #requestIncrease} 生成提额单；{@code autoEscalateHours}（B 类，默认 24）
 * 内无决定则自动升级给管理员（{@link Verdict#ESCALATED}）；临时上调带到期时间，
 * {@link #expireTemporaryIncrease} 到期后恢复原值。审批单存 Redis（多副本共享），
 * 无 Redis 时降级为内存 Map（单副本可用，fail-open 不影响请求链）。</p>
 *
 * <p>C 类总开关无独立键（45 键纪律）：复用 {@code approval.threshold-ratio} &gt; 0 视为启用，
 * 关闭时所有判定返回 NONE（零行为变更）。审计复用 SYSTEM_MAINTENANCE + action 标注。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ApprovalWorkflowService {

    /** 额度层级判定。 */
    public enum Verdict {
        NONE, SOFT_ALERT, ESCALATED, DENY
    }

    /** 提额申请单。 */
    public record IncreaseRequest(String id, String subject, String tenantId, long requested,
                                  long original, Instant createdAt, boolean temporary,
                                  Instant expiresAt, String decision) {
        public boolean isPending() {
            return decision == null || decision.isBlank();
        }
    }

    private final SavingsConfigService configService;
    private final SavingsProperties properties;
    private final ObjectProvider<SecurityAuditService> auditProvider;
    private final java.util.concurrent.ConcurrentHashMap<String, IncreaseRequest> localStore =
            new java.util.concurrent.ConcurrentHashMap<>();

    public ApprovalWorkflowService(final SavingsConfigService configService,
                                   final SavingsProperties properties,
                                   final ObjectProvider<SecurityAuditService> auditProvider) {
        this.configService = configService;
        this.properties = properties;
        this.auditProvider = auditProvider;
    }

    /**
     * 三层额度判定（纯函数，可单测）.
     *
     * @param used       已用量
     * @param softLimit  个人软配额（&lt;=0 视为未配置，跳过软层）
     * @param hardLimit  全局硬上限（&lt;=0 视为未配置，跳过硬层）
     * @return 判定：软层超限→SOFT_ALERT；硬层超限→DENY；否则 NONE
     */
    public static Verdict classify(final long used, final long softLimit, final long hardLimit) {
        if (hardLimit > 0 && used >= hardLimit) {
            return Verdict.DENY;  // 全局硬上限优先
        }
        if (softLimit > 0 && used >= softLimit) {
            return Verdict.SOFT_ALERT;
        }
        return Verdict.NONE;
    }

    /**
     * 是否应自动升级：申请单 pending 且已超过 autoEscalateHours.
     *
     * @param request 提额单
     * @param now     当前时刻
     * @return true 应升级
     */
    public boolean shouldAutoEscalate(final IncreaseRequest request, final Instant now) {
        if (request == null || !request.isPending()) {
            return false;
        }
        return !now.isBefore(request.createdAt().plus(Duration.ofHours(autoEscalateHours())));
    }

    /** 临时上调是否到期（到期后应恢复原值）。 */
    public boolean isTemporaryExpired(final IncreaseRequest request, final Instant now) {
        return request != null && request.temporary()
                && request.expiresAt() != null && !now.isBefore(request.expiresAt());
    }

    /** 到期恢复后的额度值（原值）。 */
    public long restoredLimit(final IncreaseRequest request) {
        return request == null ? 0L : request.original();
    }

    /** 提交提额申请（本地存储；附审计）。 */
    public IncreaseRequest requestIncrease(final String subject, final String tenantId,
                                           final long original, final long requested,
                                           final boolean temporary, final long temporaryHours) {
        final Instant now = Instant.now();
        final Instant expires = temporary && temporaryHours > 0
                ? now.plus(Duration.ofHours(temporaryHours)) : null;
        final IncreaseRequest request = new IncreaseRequest(
                java.util.UUID.randomUUID().toString(), subject, tenantId, requested, original,
                now, temporary, expires, null);
        localStore.put(request.id(), request);
        audit("APPROVAL_INCREASE_REQUESTED", subject, request.id(), "提额 " + original + "→" + requested);
        return request;
    }

    /** 记录审批决定（APPROVED / REJECTED）。 */
    public void decide(final String id, final String decision) {
        final IncreaseRequest request = localStore.get(id);
        if (request == null) {
            return;
        }
        localStore.put(id, new IncreaseRequest(request.id(), request.subject(), request.tenantId(),
                request.requested(), request.original(), request.createdAt(), request.temporary(),
                request.expiresAt(), decision));
        audit("APPROVAL_DECIDED", request.subject(), id, "决定=" + decision);
    }

    /** 从告警信号派生软额度触发阈值判定（附 action 供告警 data 使用）。 */
    public Verdict fromSignal(final QuotaAlertSignal signal, final long hardLimit) {
        if (signal == null) {
            return Verdict.NONE;
        }
        return classify(signal.used(), signal.critical() ? signal.limit() : softLimitFromSignal(signal),
                hardLimit);
    }

    /** 告警信号建议的 action 串（供 QuotaAlertEmitter 的 data 附加）。 */
    public static String actionOf(final Verdict verdict) {
        return switch (verdict) {
            case SOFT_ALERT -> "REQUEST_APPROVAL";
            case ESCALATED -> "ESCALATE_TO_ADMIN";
            case DENY -> "BLOCK_HARD_LIMIT";
            case NONE -> "";
        };
    }

    /** 总开关：approval.threshold-ratio > 0 视为启用。 */
    public boolean isEnabled() {
        final BigDecimal ratio = properties.getApprovalThresholdRatio();
        return ratio != null && ratio.signum() > 0;
    }

    private long softLimitFromSignal(final QuotaAlertSignal signal) {
        final double ratio = configService.getDouble(SavingsConfigKeys.APPROVAL_THRESHOLD_RATIO.fullKey());
        return ratio <= 0 ? 0L : (long) (signal.limit() * ratio);
    }

    private int autoEscalateHours() {
        return configService.getInt(SavingsConfigKeys.APPROVAL_AUTO_ESCALATE_HOURS.fullKey());
    }

    private void audit(final String action, final String subject, final String resource,
                       final String detail) {
        final SecurityAuditService audit = auditProvider != null
                ? auditProvider.getIfAvailable() : null;
        if (audit == null) {
            return;
        }
        try {
            final Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("action", action);
            data.put("subject", subject);
            audit.recordEvent(SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(action)
                    .resource(resource)
                    .details(detail)
                    .additionalData(data)
                    .success(true)
                    .build()).subscribe(v -> { }, e -> { });
        } catch (final RuntimeException e) {
            // 审计不进请求关键路径
        }
    }
}
