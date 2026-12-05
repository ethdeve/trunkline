package org.unreal.modelrouter.monitor.tracing.query;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.monitor.tracing.memory.TracingMemoryManager;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P9-4：失败链路单独保留 + 归档回查。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TraceQueryService 异常链路保留")
class TraceQueryServiceErrorRetentionTest {

    @Mock
    private TracingMemoryManager memoryManager;

    @Mock
    private TraceArchiveService archiveService;

    private TraceQueryService service;

    @BeforeEach
    void setUp() {
        service = new TraceQueryService(memoryManager, null, null, archiveService, null);
    }

    @Test
    @DisplayName("只有失败链路触发归档，正常链路不写归档")
    void onlyErrorTracesAreArchived() {
        service.recordTraceSync("err", "gateway", List.of(span("s1", "err", true)), 10.0);
        service.recordTraceSync("ok", "gateway", List.of(span("s2", "ok", false)), 10.0);

        verify(archiveService, times(1)).archiveAsync(any());
    }

    @Test
    @DisplayName("内存未命中时回查归档链路")
    void shouldFallBackToArchive() {
        when(memoryManager.getCachedTraceData(any())).thenReturn(Mono.empty());
        TraceQueryService.SpanRecord span = span("s1", "archived", true);
        TraceQueryService.TraceChainStats stats = new TraceQueryService.TraceChainStats(
            1, 10.0, 10.0, 10.0, 1, 1);
        TraceQueryService.TraceChain archived = new TraceQueryService.TraceChain(
            "archived", "gateway", List.of(span), stats, Instant.now());
        when(archiveService.loadArchivedChain("archived")).thenReturn(Optional.of(archived));

        TraceQueryService.TraceChain result = service.getTraceChain("archived").block();

        assertNotNull(result);
        assertEquals("archived", result.getTraceId());
        assertEquals(1, result.getSpans().size());
    }

    private static TraceQueryService.SpanRecord span(String spanId, String traceId, boolean error) {
        Instant now = Instant.now();
        return new TraceQueryService.SpanRecord(
            spanId, traceId, "op", now, now.plusMillis(10), 10.0, error,
            error ? "500" : "200", Map.of());
    }
}
