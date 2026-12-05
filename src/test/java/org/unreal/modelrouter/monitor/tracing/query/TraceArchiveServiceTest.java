package org.unreal.modelrouter.monitor.tracing.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.unreal.modelrouter.monitor.tracing.config.TracingArchiveProperties;
import org.unreal.modelrouter.persistence.jpa.entity.TraceArchiveEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TraceArchiveRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P9-4：异常链路归档行为验证。
 *
 * @author Trunkline Team
 */
@DisplayName("TraceArchiveService 异常链路归档")
class TraceArchiveServiceTest {

    private TraceArchiveRepository repository;
    private TracingArchiveProperties properties;
    private TraceArchiveService service;

    @BeforeEach
    void setUp() {
        repository = mock(TraceArchiveRepository.class);
        properties = new TracingArchiveProperties();
        properties.setEnabled(true);
        properties.setRetentionDays(7);
        service = new TraceArchiveService(repository, properties, new ObjectMapper().findAndRegisterModules());
    }

    @Test
    @DisplayName("归档写入失败链路并带上错误计数")
    void archivesErrorTrace() {
        service.archiveAsync(record("trace-err", true));

        ArgumentCaptor<TraceArchiveEntity> captor = ArgumentCaptor.forClass(TraceArchiveEntity.class);
        verify(repository).save(captor.capture());
        assertEquals("trace-err", captor.getValue().getTraceId());
        assertEquals(1, captor.getValue().getErrorCount());
        assertTrue(captor.getValue().getSpansJson().contains("spanKind"));
    }

    @Test
    @DisplayName("关闭归档后不落库")
    void disabledSkipsArchive() {
        properties.setEnabled(false);

        service.archiveAsync(record("trace-err", true));

        verify(repository, never()).save(any(TraceArchiveEntity.class));
    }

    @Test
    @DisplayName("可按 traceId 把归档还原成链路")
    void loadsArchivedChain() {
        TraceArchiveEntity entity = TraceArchiveEntity.builder()
            .traceId("trace-err")
            .createdAt(Instant.now())
            .service("gateway")
            .operation("POST /v1/chat/completions")
            .durationMs(20.0)
            .statusCode("200")
            .errorCount(1)
            .spansJson("[{\"spanId\":\"s1\",\"traceId\":\"trace-err\",\"operationName\":\"POST /v1/chat/completions\","
                + "\"startTime\":\"2026-11-15T10:00:00Z\",\"endTime\":\"2026-11-15T10:00:00.020Z\","
                + "\"duration\":20.0,\"error\":false,\"statusCode\":\"200\",\"parentSpanId\":null,"
                + "\"spanKind\":\"SERVER\"},"
                + "{\"spanId\":\"s2\",\"traceId\":\"trace-err\",\"operationName\":\"Adapter.x\","
                + "\"startTime\":\"2026-11-15T10:00:00.003Z\",\"endTime\":\"2026-11-15T10:00:00.015Z\","
                + "\"duration\":12.0,\"error\":true,\"statusCode\":\"502\",\"parentSpanId\":\"s1\","
                + "\"spanKind\":\"CLIENT\"}]")
            .build();
        when(repository.findById("trace-err")).thenReturn(Optional.of(entity));

        Optional<TraceQueryService.TraceChain> chain = service.loadArchivedChain("trace-err");

        assertTrue(chain.isPresent());
        assertEquals(2, chain.get().getSpans().size());
        assertEquals(2, chain.get().getStats().getDepth());
        assertEquals(1, chain.get().getStats().getErrorCount());
        assertEquals("SERVER", chain.get().getSpans().get(0).getSpanKind());
    }

    @Test
    @DisplayName("清理按保留天数删除过期行")
    void cleanupDeletesOldRows() {
        when(repository.deleteOlderThan(any(Instant.class))).thenReturn(3);

        service.cleanup();

        verify(repository).deleteOlderThan(any(Instant.class));
    }

    private static TraceQueryService.TraceRecord record(final String traceId, final boolean error) {
        Instant start = Instant.now();
        TraceQueryService.SpanRecord span = new TraceQueryService.SpanRecord(
            "span-1", traceId, "op", start, start.plusMillis(10), 10.0, error,
            error ? "500" : "200", Map.of());
        return new TraceQueryService.TraceRecord(traceId, "gateway", List.of(span), 10.0, start);
    }
}
