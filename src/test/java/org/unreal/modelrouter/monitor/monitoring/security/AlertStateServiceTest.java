/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.store.StoreManager;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AlertStateService} 单测（v0.3.0 V0-2）。
 *
 * <p>覆盖读改写原子性、30 天/5000 条裁剪、审计隔离（SYSTEM_MAINTENANCE）、
 * MUTED 到期恢复可见与状态展示。</p>
 *
 * @author Trunkline Team
 */
@DisplayName("AlertStateService 告警状态闭环测试")
class AlertStateServiceTest {

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private StoreManager storeManager;
    private SecurityAuditService auditService;
    private AlertStateService service;
    private final AtomicReference<Map<String, Object>> backing = new AtomicReference<>(Map.of());

    @BeforeEach
    void setUp() {
        storeManager = mock(StoreManager.class);
        auditService = mock(SecurityAuditService.class);
        when(auditService.recordEvent(any())).thenReturn(Mono.empty());
        when(storeManager.getConfig(any())).thenAnswer(inv -> backing.get());
        when(storeManager.mutateConfig(eq(AlertStateService.CONFIG_KEY), any())).thenAnswer(inv -> {
            final UnaryOperator<Map<String, Object>> mutator = inv.getArgument(1);
            // 忠实模拟 StoreManager 默认实现的 synchronized 临界区，保证读改写原子
            synchronized (backing) {
                final Map<String, Object> updated = mutator.apply(backing.get());
                if (updated != null) {
                    backing.set(updated);
                }
                return updated;
            }
        });
        service = new AlertStateService(storeManager, auditService);
    }

    @Test
    @DisplayName("mark 写入状态并落 SYSTEM_MAINTENANCE 审计，不写 SECURITY_ALERT")
    void markWritesStateAndIsolatedAudit() {
        service.mark("evt-1", AlertStateService.STATUS_ACK, "alice", null).block();

        final Map<String, Object> state = backing.get();
        assertEquals(1, state.size());
        assertEquals(AlertStateService.STATUS_ACK,
                AlertStateService.statusOf(state.get("evt-1")));

        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(auditService, atLeastOnce()).recordEvent(captor.capture());
        final SecurityAuditEvent audit = captor.getValue();
        assertEquals(AuditEventType.SYSTEM_MAINTENANCE.name(), audit.getEventType());
        assertEquals("ALERT_HANDLED", audit.getAction());
        assertEquals("ALERT_STATE_CHANGE", audit.getAdditionalData().get("eventKind"));
        assertEquals("alice", audit.getAdditionalData().get("operator"));
        assertFalse(AuditEventType.SECURITY_ALERT.name().equals(audit.getEventType()));
        verify(storeManager).mutateConfig(eq(AlertStateService.CONFIG_KEY), any());
    }

    @Test
    @DisplayName("审计失败不影响状态写入主流程")
    void auditFailureDoesNotRollbackState() {
        when(auditService.recordEvent(any())).thenReturn(Mono.error(new RuntimeException("audit down")));

        service.mark("evt-2", AlertStateService.STATUS_RESOLVED, "bob", null).block();

        assertEquals(AlertStateService.STATUS_RESOLVED,
                AlertStateService.statusOf(backing.get().get("evt-2")));
    }

    @Test
    @DisplayName("并发 mark 两次不丢状态（经 mutateConfig 原子读改写）")
    void concurrentMarksKeepBothStates() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        final CountDownLatch latch = new CountDownLatch(2);
        try {
            pool.submit(() -> {
                service.mark("evt-a", AlertStateService.STATUS_ACK, "u1", null).block();
                latch.countDown();
            });
            pool.submit(() -> {
                service.mark("evt-b", AlertStateService.STATUS_RESOLVED, "u2", null).block();
                latch.countDown();
            });
            assertTrue(latch.await(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        // 跨副本原子性由 JpaStoreManager 的行锁契约保证（见 StoreManager#mutateConfig javadoc）
        assertEquals(2, backing.get().size());
        assertNotNull(backing.get().get("evt-a"));
        assertNotNull(backing.get().get("evt-b"));
    }

    @Test
    @DisplayName("裁剪：超过 5000 条淘汰最旧，30 天前的条目淘汰")
    void prunesOverCapAndOldEntries() {
        final Map<String, Object> seeded = new LinkedHashMap<>();
        final LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < 5001; i++) {
            seeded.put("old-" + i, entry(AlertStateService.STATUS_ACK, null,
                    now.minusMinutes(5001 - i).format(FORMATTER)));
        }
        seeded.put("too-old", entry(AlertStateService.STATUS_ACK, null,
                now.minusDays(31).format(FORMATTER)));
        backing.set(seeded);

        service.mark("fresh", AlertStateService.STATUS_ACK, "alice", null).block();

        final Map<String, Object> state = backing.get();
        assertFalse(state.containsKey("too-old"));
        assertFalse(state.containsKey("old-0"));
        assertEquals(5000, state.size());
        assertTrue(state.containsKey("fresh"));
    }

    @Test
    @DisplayName("listActive：RESOLVED 与静默未到期隐藏，MUTED 到期恢复可见")
    void listActiveFiltersResolvedAndMuted() {
        final Map<String, Object> seeded = new ConcurrentHashMap<>();
        final LocalDateTime now = LocalDateTime.now();
        seeded.put("open", entry(AlertStateService.STATUS_ACK, null, now.format(FORMATTER)));
        seeded.put("resolved", entry(AlertStateService.STATUS_RESOLVED, null, now.format(FORMATTER)));
        seeded.put("muted-future", entry(AlertStateService.STATUS_MUTED,
                now.plusHours(1).format(FORMATTER), now.format(FORMATTER)));
        seeded.put("muted-expired", entry(AlertStateService.STATUS_MUTED,
                now.minusMinutes(1).format(FORMATTER), now.format(FORMATTER)));
        backing.set(seeded);

        final Map<String, Object> active = service.listActive().block();
        assertNotNull(active);
        assertTrue(active.containsKey("open"));
        assertTrue(active.containsKey("muted-expired"));
        assertFalse(active.containsKey("resolved"));
        assertFalse(active.containsKey("muted-future"));
    }

    @Test
    @DisplayName("无状态 getAll 返回空表而非 null")
    void getAllReturnsEmptyWhenMissing() {
        backing.set(null);
        when(storeManager.getConfig(any())).thenReturn(null);
        final Map<String, Object> all = service.getAll().block();
        assertNotNull(all);
        assertTrue(all.isEmpty());
    }

    private static Map<String, Object> entry(final String status, final String until, final String at) {
        final Map<String, Object> entry = new HashMap<>();
        entry.put("status", status);
        entry.put("until", until);
        entry.put("by", "alice");
        entry.put("at", at);
        return entry;
    }
}
