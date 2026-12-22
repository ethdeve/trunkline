/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.jpa.entity.SecurityAuditEventEntity;
import org.unreal.modelrouter.persistence.jpa.repository.SecurityAuditEventRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** P2 使用分析：只从审计 metadata 派生指标，无新表、无新埋点。 */
class AssistantAnalyticsServiceTest {

    private SecurityAuditEventRepository repository;
    private AssistantAnalyticsService service;

    @BeforeEach
    void setUp() {
        repository = mock(SecurityAuditEventRepository.class);
        service = new AssistantAnalyticsService(repository, new ObjectMapper());
    }

    @SuppressWarnings("unchecked")
    private static SecurityAuditEventEntity event(final Map<String, Object> metadata) {
        final SecurityAuditEventEntity e = new SecurityAuditEventEntity();
        try {
            e.setMetadata(new ObjectMapper().writeValueAsString(metadata));
        } catch (final Exception ex) {
            throw new IllegalStateException(ex);
        }
        e.setTimestamp(LocalDateTime.now());
        return e;
    }

    private static Map<String, Object> md(final String outcome, final String taskType,
                                          final boolean guardrail, long firstTokenMs) {
        return Map.of("outcome", outcome, "taskType", taskType,
                "guardrailHit", guardrail, "firstTokenMs", firstTokenMs);
    }

    @Test
    @DisplayName("命中率/guardrail 率/未命中 TOP 从审计 metadata 派生")
    void aggregatesFromMetadata() {
        when(repository.findByConditions(any(), any(), any(), nullable(String.class),
                eq("assistant"), nullable(String.class), nullable(Boolean.class),
                nullable(String.class), nullable(SecurityAuditEventEntity.RiskLevel.class),
                any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of(
                        event(md("SUCCESS", "config-qa", false, 800)),
                        event(md("SUCCESS", "config-qa", false, 1600)),
                        event(md("NO_HIT", "config-qa", false, 0)),
                        event(md("GUARDRAIL_BLOCKED", "config-qa", true, 0))
                )));

        final AssistantAnalyticsService.Analytics a = service.aggregate(30).block();
        assertNotNull(a);
        assertEquals(4, a.total());
        assertEquals(2, a.success());
        assertEquals(1, a.noHit());
        assertEquals(1, a.guardrailBlocked());
        assertEquals(50.0, a.hitRate());
        assertEquals(25.0, a.guardrailRate());
        assertEquals(1600L, a.firstTokenP95Ms());
        assertEquals("config-qa", a.topNoHitQuestions().get(0).label());

        final ArgumentCaptor<List<AuditEventType>> types = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(repository).findByConditions(any(), any(), types.capture(),
                nullable(String.class), eq("assistant"), nullable(String.class), nullable(Boolean.class),
                nullable(String.class), nullable(SecurityAuditEventEntity.RiskLevel.class),
                any(PageRequest.class));
        assertEquals(List.of(AuditEventType.SYSTEM_MAINTENANCE), types.getValue());
    }

    @Test
    @DisplayName("天数越界被夹到 1..90，空数据返回零值分析")
    void clampsWindowAndHandlesEmpty() {
        when(repository.findByConditions(any(), any(), any(), nullable(String.class),
                eq("assistant"), nullable(String.class), nullable(Boolean.class),
                nullable(String.class), nullable(SecurityAuditEventEntity.RiskLevel.class),
                any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of()));

        final AssistantAnalyticsService.Analytics a = service.aggregate(999).block();
        assertNotNull(a);
        assertEquals(0, a.total());
        assertEquals(0.0, a.hitRate());
        assertTrue(a.topNoHitQuestions().isEmpty());
        final ArgumentCaptor<LocalDateTime> start = ArgumentCaptor.forClass(LocalDateTime.class);
        org.mockito.Mockito.verify(repository).findByConditions(start.capture(), any(), any(),
                nullable(String.class), eq("assistant"), nullable(String.class), nullable(Boolean.class),
                nullable(String.class), nullable(SecurityAuditEventEntity.RiskLevel.class),
                any(PageRequest.class));
        assertTrue(start.getValue().isAfter(LocalDateTime.now().minusDays(91)));
    }
}
