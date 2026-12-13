package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T2.1 G4: AnomalyActionRouter 分级处置测试（验收①②④）.
 */
@DisplayName("T2.1 异常流量处置路由测试")
class AnomalyActionRouterTest {

    private SavingsProperties properties;
    private SavingsConfigService configService;
    private SecurityAuditService audit;
    private AnomalyActionRouter router;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new SavingsProperties();
        properties.setAnomalyDetectionEnabled(true);
        properties.setAnomalyMode("DETECT");
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        configService = new SavingsConfigService(properties, new SavingsRuntimeOverride(),
                noRedis, 1, false);
        audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(reactor.core.publisher.Mono.empty());
        final ObjectProvider<SecurityAuditService> auditProvider = mock(ObjectProvider.class);
        lenient().when(auditProvider.getIfAvailable()).thenReturn(audit);
        router = new AnomalyActionRouter(properties, configService, auditProvider);
    }

    private static AnomalySignal signal(final long observed, final long threshold) {
        return new AnomalySignal(AnomalySignal.Dimension.TOKEN,
                AnomalySignal.Pattern.FREQUENCY, 60, observed, threshold, observed > threshold);
    }

    @Test
    @DisplayName("detect 模式：异常只审计不拦截（验收①）")
    void detectOnlyAudits() {
        assertEquals(AnomalyActionRouter.Decision.OBSERVE, router.route(signal(600, 500), "task-a"));
        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertEquals(AnomalyActionRouter.ACTION_ANOMALY_TRAFFIC, captor.getValue().getAction());
        assertEquals("SYSTEM_MAINTENANCE", captor.getValue().getEventType());
    }

    @Test
    @DisplayName("白名单归属方直放：无审计（验收②）")
    @SuppressWarnings("unchecked")
    void whitelistedBypasses() {
        // 通过 SavingsRuntimeOverride 注入白名单覆盖值（键族 governance.anomaly.whitelist.*）
        final SavingsRuntimeOverride overrides = mock(SavingsRuntimeOverride.class);
        when(overrides.get(org.mockito.ArgumentMatchers.contains("whitelist"))).thenReturn("true");
        configService = new SavingsConfigService(properties, overrides,
                mock(ObjectProvider.class), 1, false);
        final ObjectProvider<SecurityAuditService> auditProvider = mock(ObjectProvider.class);
        when(auditProvider.getIfAvailable()).thenReturn(audit);
        router = new AnomalyActionRouter(properties, configService, auditProvider);

        assertEquals(AnomalyActionRouter.Decision.NONE, router.route(signal(600, 500), "task-a"));
        verify(audit, never()).recordEvent(any());
    }

    @Test
    @DisplayName("enforce 模式：先限速观察，超 2 倍阈值才熔断（验收④）")
    void enforceEscalates() {
        properties.setAnomalyMode("ENFORCE");
        assertEquals(AnomalyActionRouter.Decision.SOFT_LIMIT, router.route(signal(600, 500), "task-a"));
        assertEquals(AnomalyActionRouter.Decision.HARD_LIMIT, router.route(signal(1100, 500), "task-a"));
    }

    @Test
    @DisplayName("开关关闭 / 非异常信号：无动作无审计")
    void disabledOrNormalNoAction() {
        properties.setAnomalyDetectionEnabled(false);
        assertEquals(AnomalyActionRouter.Decision.NONE, router.route(signal(600, 500), "task-a"));
        properties.setAnomalyDetectionEnabled(true);
        assertEquals(AnomalyActionRouter.Decision.NONE, router.route(signal(400, 500), "task-a"));
        verify(audit, never()).recordEvent(any());
    }

    @Test
    @DisplayName("isEnabled 随 C 类开关变更")
    void enabledFlag() {
        assertTrue(router.isEnabled());
        properties.setAnomalyDetectionEnabled(false);
        assertFalse(router.isEnabled());
    }
}
