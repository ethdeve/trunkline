package org.unreal.modelrouter.config.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.config.event.AuditLogEvent;
import org.unreal.modelrouter.persistence.jpa.entity.ConfigAuditLogEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ConfigAuditLogRepository;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.verify;

/**
 * P9-3：审计事件落库时把 traceId 写入独立列。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ConfigAuditEventListener 审计落库")
class ConfigAuditEventListenerTest {

    @Mock
    private ConfigAuditLogRepository repository;

    @Test
    @DisplayName("data.traceId 写入 config_audit_log.trace_id")
    void shouldPersistTraceIdColumn() throws Exception {
        ConfigAuditEventListener listener = new ConfigAuditEventListener(repository, new ObjectMapper());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("method", "PUT");
        data.put("path", "/api/config/instance/chat/10");
        data.put("status", 200);
        data.put("traceId", "trace-123");

        listener.onAuditLog(AuditLogEvent.serviceConfig(
            "config.instance.update", "/api/config/instance/chat/10", data, "alice"));

        ArgumentCaptor<ConfigAuditLogEntity> captor = ArgumentCaptor.forClass(ConfigAuditLogEntity.class);
        verify(repository).save(captor.capture());
        ConfigAuditLogEntity entity = captor.getValue();
        assertEquals("trace-123", entity.getTraceId());
        assertEquals("config.instance.update", entity.getChangeType());
        assertFalse(entity.getDescription().contains("body"));
    }

    @Test
    @DisplayName("data 无 traceId 时独立列留空")
    void shouldLeaveTraceIdNullWhenAbsent() {
        ConfigAuditEventListener listener = new ConfigAuditEventListener(repository, new ObjectMapper());
        listener.onAuditLog(AuditLogEvent.serviceConfig(
            "config.instance.update", "/api/config/instance/chat/10", Map.of("status", 200), "alice"));

        ArgumentCaptor<ConfigAuditLogEntity> captor = ArgumentCaptor.forClass(ConfigAuditLogEntity.class);
        verify(repository).save(captor.capture());
        assertEquals(null, captor.getValue().getTraceId());
    }
}
