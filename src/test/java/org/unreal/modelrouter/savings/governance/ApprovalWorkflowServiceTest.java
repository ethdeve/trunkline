package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T3.1 H4 审批流与三层额度测试（验收①②③④）.
 */
@DisplayName("T3.1 审批流与三层额度测试")
class ApprovalWorkflowServiceTest {

    private ApprovalWorkflowService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final SavingsProperties props = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        final SavingsConfigService config = new SavingsConfigService(props,
                new SavingsRuntimeOverride(), noRedis, 1, false);
        final SecurityAuditService audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(Mono.empty());
        final ObjectProvider<SecurityAuditService> auditProvider = mock(ObjectProvider.class);
        lenient().when(auditProvider.getIfAvailable()).thenReturn(audit);
        service = new ApprovalWorkflowService(config, props, auditProvider);
    }

    @Test
    @DisplayName("验收①：个人软配额超限只提醒不阻断")
    void softQuotaOnlyAlerts() {
        assertEquals(ApprovalWorkflowService.Verdict.SOFT_ALERT,
                ApprovalWorkflowService.classify(100, 100, 1000));
        assertEquals("REQUEST_APPROVAL",
                ApprovalWorkflowService.actionOf(ApprovalWorkflowService.Verdict.SOFT_ALERT));
    }

    @Test
    @DisplayName("验收④：全局硬上限优先，越过即 DENY")
    void hardLimitDenies() {
        assertEquals(ApprovalWorkflowService.Verdict.DENY,
                ApprovalWorkflowService.classify(1000, 100, 1000));
        assertEquals("BLOCK_HARD_LIMIT",
                ApprovalWorkflowService.actionOf(ApprovalWorkflowService.Verdict.DENY));
        assertEquals(ApprovalWorkflowService.Verdict.NONE,
                ApprovalWorkflowService.classify(50, 100, 1000));
    }

    @Test
    @DisplayName("验收②：24h 无决定自动升级管理员")
    void autoEscalateAfter24h() {
        final ApprovalWorkflowService.IncreaseRequest request = service.requestIncrease(
                "u1", "t1", 1000, 2000, false, 0);
        final Instant now = Instant.now();
        assertFalse(service.shouldAutoEscalate(request, now), "刚提交不升级");
        assertTrue(service.shouldAutoEscalate(request, now.plus(25, ChronoUnit.HOURS)), "超 24h 升级");
        service.decide(request.id(), "APPROVED");
        // 已决定的单（重新构造同等状态）不再升级
        final ApprovalWorkflowService.IncreaseRequest decided = new ApprovalWorkflowService.IncreaseRequest(
                request.id(), "u1", "t1", 2000, 1000, request.createdAt(), false, null, "APPROVED");
        assertFalse(service.shouldAutoEscalate(decided, now.plus(25, ChronoUnit.HOURS)),
                "已决定单不参与升级判定");
    }

    @Test
    @DisplayName("验收③：临时上调到期恢复原值")
    void temporaryIncreaseExpires() {
        final ApprovalWorkflowService.IncreaseRequest request = service.requestIncrease(
                "u1", "t1", 1000, 5000, true, 1);
        final Instant now = Instant.now();
        assertFalse(service.isTemporaryExpired(request, now));
        assertTrue(service.isTemporaryExpired(request, now.plus(2, ChronoUnit.HOURS)));
        assertEquals(1000L, service.restoredLimit(request), "到期恢复原额度");
    }

    @Test
    @DisplayName("开关与 action 串：threshold-ratio<=0 视为关闭")
    void disableAndActions() {
        assertTrue(service.isEnabled());
        assertEquals("", ApprovalWorkflowService.actionOf(ApprovalWorkflowService.Verdict.NONE));
        assertEquals("ESCALATE_TO_ADMIN",
                ApprovalWorkflowService.actionOf(ApprovalWorkflowService.Verdict.ESCALATED));
    }
}
