/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.quota;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.monitor.monitoring.security.AlertStateService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link QuotaAlertEmitter} 单测（QA-2 门槛）：冷却命中跳过 / MUTED 跳过 /
 * RESOLVED 同周期跳过 / dedupKey 构造 / 审计字段断言 / 不调 recordSecurityViolation。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QuotaAlertEmitter 去重与落库")
class QuotaAlertEmitterTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(LocalDateTime.of(2026, 12, 9, 14, 30).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 9, 14, 30);
    private static final String DEDUP = "quota:api_key:tenant-a:key-1:day:requests";

    @Mock
    private ExtendedSecurityAuditService auditService;
    @Mock
    private AlertStateService alertStateService;

    private QuotaAlertProperties properties;
    private QuotaAlertEmitter emitter;

    @BeforeEach
    void setUp() {
        properties = new QuotaAlertProperties();
        properties.setCooldownMinutes(60);
        emitter = new QuotaAlertEmitter(auditService, alertStateService, properties, FIXED_CLOCK);
        when(auditService.findAuditEvents(any())).thenReturn(Flux.empty());
        when(alertStateService.getAll()).thenReturn(Mono.just(Map.of()));
        when(auditService.recordEvent(any())).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("无历史告警：落库，审计字段齐全且 severity=WARNING")
    void emitThreshold_noHistory_persists() {
        final boolean emitted = emitter.emitThreshold(signal(false), DEDUP).then(Mono.just(true)).block();
        assertTrue(emitted);

        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(auditService).recordEvent(captor.capture());
        final SecurityAuditEvent event = captor.getValue();
        assertEquals("SECURITY_ALERT", event.getEventType());
        assertEquals(QuotaAlertEmitter.ALERT_THRESHOLD, event.getAction());
        assertTrue(event.isSuccess());
        assertEquals("WARNING", event.getAdditionalData().get("severity"));
        assertEquals(DEDUP, event.getAdditionalData().get("dedupKey"));
        assertEquals("API_KEY", event.getAdditionalData().get("targetType"));
        assertEquals("key-1", event.getAdditionalData().get("targetId"));
        assertEquals(180L, event.getAdditionalData().get("used"));
        assertEquals(200L, event.getAdditionalData().get("limit"));
        assertFalse(event.getAdditionalData().containsKey("userId"), "不放独立身份字段");
    }

    @Test
    @DisplayName("触顶 critical：severity=HIGH，description 含 429 提示")
    void emitThreshold_critical_highSeverity() {
        emitter.emitThreshold(signal(true), DEDUP).block();
        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(auditService).recordEvent(captor.capture());
        assertEquals("HIGH", captor.getValue().getAdditionalData().get("severity"));
        assertTrue(String.valueOf(captor.getValue().getAdditionalData().get("description")).contains("429"));
    }

    @Test
    @DisplayName("冷却命中：同 dedupKey 最近告警未过冷却期 → 跳过不落库")
    void emitThreshold_inCooldown_skip() {
        when(auditService.findAuditEvents(any())).thenReturn(Flux.just(
                auditEvent("e-1", DEDUP, NOW.minusMinutes(10))));

        emitter.emitThreshold(signal(false), DEDUP).block();

        verify(auditService, never()).recordEvent(any());
    }

    @Test
    @DisplayName("MUTED 未到期：跳过；MUTED 已到期：允许")
    void emitThreshold_muted() {
        when(auditService.findAuditEvents(any())).thenReturn(Flux.just(
                auditEvent("e-1", DEDUP, NOW.minusMinutes(120))));
        final Map<String, Object> muted = Map.of("status", AlertStateService.STATUS_MUTED,
                "until", NOW.plusHours(2).toString());
        when(alertStateService.getAll()).thenReturn(Mono.just(Map.of("e-1", muted)));

        emitter.emitThreshold(signal(false), DEDUP).block();
        verify(auditService, never()).recordEvent(any());
    }

    @Test
    @DisplayName("RESOLVED 同周期跳过；跨天允许")
    void emitThreshold_resolvedSamePeriod() {
        when(auditService.findAuditEvents(any())).thenReturn(Flux.just(
                auditEvent("e-1", DEDUP, NOW.minusMinutes(120))));
        final Map<String, Object> resolvedToday = Map.of("status", AlertStateService.STATUS_RESOLVED,
                "at", NOW.minusHours(1).toString());
        when(alertStateService.getAll()).thenReturn(Mono.just(Map.of("e-1", resolvedToday)));

        emitter.emitThreshold(signal(false), DEDUP).block();
        verify(auditService, never()).recordEvent(any());
    }

    @Test
    @DisplayName("suppressed 纯函数：MUTED 到期 / RESOLVED 跨周期 → false")
    void suppressed_pureFunction() {
        final Map<String, Object> mutedExpired = Map.of("status", AlertStateService.STATUS_MUTED,
                "until", NOW.minusMinutes(1).toString());
        assertFalse(emitter.suppressed(mutedExpired, NOW, "DAY"));

        final Map<String, Object> resolvedYesterday = Map.of("status", AlertStateService.STATUS_RESOLVED,
                "at", NOW.minusDays(1).toString());
        assertFalse(emitter.suppressed(resolvedYesterday, NOW, "DAY"));

        final Map<String, Object> resolvedToday = Map.of("status", AlertStateService.STATUS_RESOLVED,
                "at", NOW.minusHours(2).toString());
        assertTrue(emitter.suppressed(resolvedToday, NOW, "DAY"), "同日 RESOLVED 抑制");
        assertTrue(emitter.suppressed(resolvedToday, NOW, "MONTH"), "同月 RESOLVED 抑制");
        assertFalse(emitter.suppressed(resolvedToday, NOW, "HOUR"), "跨小时 RESOLVED 不抑制");
        final Map<String, Object> resolvedSameHour = Map.of("status", AlertStateService.STATUS_RESOLVED,
                "at", NOW.minusMinutes(15).toString());
        assertTrue(emitter.suppressed(resolvedSameHour, NOW, "HOUR"), "同小时 RESOLVED 抑制");
    }

    @Test
    @DisplayName("dedupKey 含租户段：不同租户同名池不互相抑制")
    void dedupKey_tenantSegment() {
        final QuotaAlertSignal tenantA = new QuotaAlertSignal("VIRTUAL_MODEL", "pool-x", "tenant-a",
                "DAY", "REQUESTS", 90, 100, 90.0, 0.8, false);
        final QuotaAlertSignal tenantB = new QuotaAlertSignal("VIRTUAL_MODEL", "pool-x", "tenant-b",
                "DAY", "REQUESTS", 90, 100, 90.0, 0.8, false);
        assertEquals("quota:VIRTUAL_MODEL:tenant-a:pool-x:day:requests",
                QuotaAlertScheduler.dedupKeyOf(tenantA));
        assertEquals("quota:VIRTUAL_MODEL:tenant-b:pool-x:day:requests",
                QuotaAlertScheduler.dedupKeyOf(tenantB));
    }

    @Test
    @DisplayName("断言不调 securityMetrics.recordSecurityViolation（出口隔离契约）")
    void emitThreshold_noSecurityMetricCall() {
        // emitter 构造器根本不接收 SecurityMetrics，编译期即无法调用；此处以行为断言收口。
        emitter.emitThreshold(signal(false), DEDUP).block();
        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(auditService).recordEvent(captor.capture());
        assertEquals("SECURITY_ALERT", captor.getValue().getEventType());
        // 若未来误加 recordSecurityViolation，会需要新依赖并破坏此构造器签名 → 测试即失败。
    }

    private static QuotaAlertSignal signal(final boolean critical) {
        return new QuotaAlertSignal("API_KEY", "key-1", "tenant-a", "DAY", "REQUESTS",
                critical ? 200L : 180L, 200L, critical ? 100.0 : 90.0, 0.8, critical);
    }

    private static AuditEvent auditEvent(final String id, final String dedup, final LocalDateTime ts) {
        return new AuditEvent(id, AuditEventType.SECURITY_ALERT, null, null,
                QuotaAlertEmitter.ALERT_THRESHOLD, null, null, null, true, ts,
                Map.of("dedupKey", dedup));
    }
}
