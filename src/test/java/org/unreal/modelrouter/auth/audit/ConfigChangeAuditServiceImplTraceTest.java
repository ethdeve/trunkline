package org.unreal.modelrouter.auth.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.unreal.modelrouter.common.filter.RequestIdWebFilter;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;

/**
 * P9-3：config_change_audit_log 已有 trace_id 列，只需补填值。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ConfigChangeAuditServiceImpl trace_id 补填")
class ConfigChangeAuditServiceImplTraceTest {

    @Mock
    private ConfigChangeAuditRepository repository;

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    @DisplayName("recordChange 从 MDC 取 traceId")
    void shouldFillTraceIdFromMdc() {
        ConfigChangeAuditServiceImpl service =
            new ConfigChangeAuditServiceImpl(repository, new ObjectMapper());
        MDC.put(RequestIdWebFilter.MDC_TRACE_ID_KEY, "mdc-trace");

        service.recordConfigUpdate("trunkline-config", "MAIN", Map.of("a", 1),
            Map.of("a", 2), "alice", "127.0.0.1", "test");

        ArgumentCaptor<ConfigChangeAuditEntity> captor = ArgumentCaptor.forClass(ConfigChangeAuditEntity.class);
        verify(repository).save(captor.capture());
        assertEquals("mdc-trace", captor.getValue().getTraceId());
    }

    @Test
    @DisplayName("MDC 为空时 traceId 留空，不影响审计写入")
    void shouldLeaveTraceIdNullWhenMdcAbsent() {
        ConfigChangeAuditServiceImpl service =
            new ConfigChangeAuditServiceImpl(repository, new ObjectMapper());

        service.recordConfigUpdate("trunkline-config", "MAIN", Map.of("a", 1),
            Map.of("a", 2), "alice", "127.0.0.1", "test");

        ArgumentCaptor<ConfigChangeAuditEntity> captor = ArgumentCaptor.forClass(ConfigChangeAuditEntity.class);
        verify(repository).save(captor.capture());
        assertEquals(null, captor.getValue().getTraceId());
    }
}
