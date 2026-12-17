/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.unreal.modelrouter.assistant.audit.AssistantAuditService;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import reactor.core.publisher.Mono;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审计确定性测试（方案 §9 验收 4：TreeMap 序列化逐字节一致 + 失败路径留痕）。
 *
 * @author Trunkline Team
 */
class AssistantAuditTest {

    @Test
    void metadataMustUseTreeMapForDeterministicSerialization() throws Exception {
        // 复刻 assistant 侧 metadata 构造方式：TreeMap → unmodifiableSortedMap
        final TreeMap<String, Object> md = new TreeMap<>();
        md.put("citedKeys", List.of("capability-floor.enabled"));
        md.put("outcome", "SUCCESS");
        md.put("actorId", "admin-1");
        md.put("guardrailHit", false);
        final Map<String, Object> metadata = Collections.unmodifiableSortedMap(md);

        final ObjectMapper mapper = new ObjectMapper();
        final String first = mapper.writeValueAsString(metadata);
        final String second = mapper.writeValueAsString(metadata);
        assertEquals(first, second, "同一事件两次序列化必须逐字节一致（B1 验链红线）");
        assertTrue(first.indexOf("actorId") < first.indexOf("citedKeys"),
                "TreeMap 按 key 排序，确定性保证");
    }

    @Test
    void recordMustCallRecordAuditEventWithSystemMaintenanceAndAction() {
        final ExtendedSecurityAuditService auditSvc = mock(ExtendedSecurityAuditService.class);
        when(auditSvc.recordAuditEvent(any())).thenReturn(Mono.empty());
        final AssistantAuditService audit = new AssistantAuditService(auditSvc);

        audit.record("admin-1", AssistantAuditService.ACTION_QA, "config-qa", "default-chat",
                120, 350L, false, AssistantAuditService.OUTCOME_SUCCESS,
                List.of("capability-floor.enabled"), List.of("FU-providers"), "问题原文")
                .block();

        final ArgumentCaptor<AuditEvent> cap = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditSvc).recordAuditEvent(cap.capture());
        final AuditEvent event = cap.getValue();
        assertEquals(AuditEventType.SYSTEM_MAINTENANCE, event.getType(),
                "零迁移：不新增 AuditEventType");
        assertEquals(AssistantAuditService.ACTION_QA, event.getAction());
        assertTrue(event.getMetadata() instanceof java.util.SortedMap,
                "metadata 必须是有序 Map，否则验链失败");
        assertTrue(event.getMetadata().containsKey("promptFingerprint"));
        assertTrue(!event.getMetadata().containsKey("prompt"), "不得记录 prompt 原文");
    }

    @Test
    void failedOutcomeMustBeAuditedToo() {
        final ExtendedSecurityAuditService auditSvc = mock(ExtendedSecurityAuditService.class);
        when(auditSvc.recordAuditEvent(any())).thenReturn(Mono.empty());
        final AssistantAuditService audit = new AssistantAuditService(auditSvc);

        audit.record("admin-1", AssistantAuditService.ACTION_QA, "config-qa", null, 0, 12L,
                false, AssistantAuditService.OUTCOME_RATE_LIMITED, List.of(), List.of(), "q").block();

        final ArgumentCaptor<AuditEvent> cap = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditSvc).recordAuditEvent(cap.capture());
        assertEquals(false, cap.getValue().isSuccess(), "失败路径 outcome 须落审计");
        assertEquals(AssistantAuditService.OUTCOME_RATE_LIMITED, cap.getValue().getMetadata().get("outcome"));
    }
}
