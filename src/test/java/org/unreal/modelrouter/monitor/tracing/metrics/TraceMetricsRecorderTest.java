package org.unreal.modelrouter.monitor.tracing.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.monitor.tracing.query.TraceQueryService;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * P9-5：追踪指标名称、标签与去重。
 *
 * @author Trunkline Team
 */
@DisplayName("TraceMetricsRecorder 追踪指标")
class TraceMetricsRecorderTest {

    @Test
    @DisplayName("请求数、直方图与 5xx 错误类型指标落 Prometheus")
    void shouldRecordExpectedMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TraceMetricsRecorder recorder = new TraceMetricsRecorder(registry);

        recorder.record(trace("trace-1", "500", true));

        assertEquals(1.0, registry.get("trunkline_trace_requests_total")
            .tag("service", "gateway").tag("status", "500").counter().count());
        assertNotNull(registry.find("trunkline_trace_duration_seconds").timer());
        assertEquals(1.0, registry.get("trunkline_trace_errors_total")
            .tag("error_type", "http_5xx").counter().count());
    }

    @Test
    @DisplayName("同一 traceId 重复到达只计一次")
    void shouldDeduplicateByTraceId() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TraceMetricsRecorder recorder = new TraceMetricsRecorder(registry);
        TraceQueryService.TraceRecord trace = trace("trace-1", "200", false);

        recorder.record(trace);
        recorder.record(trace);

        assertEquals(1.0, registry.get("trunkline_trace_requests_total").counter().count());
        assertEquals(0.0, registry.find("trunkline_trace_errors_total").counter() == null
            ? 0.0 : registry.find("trunkline_trace_errors_total").counter().count());
    }

    @Test
    @DisplayName("CLIENT span 失败归为 upstream")
    void shouldClassifyUpstreamError() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TraceMetricsRecorder recorder = new TraceMetricsRecorder(registry);
        Instant now = Instant.now();
        TraceQueryService.SpanRecord entry = new TraceQueryService.SpanRecord(
            "s1", "trace-1", "POST /v1/chat/completions", now, now.plusMillis(10), 10.0,
            false, "200", Map.of(), null, TraceQueryService.SpanRecord.KIND_SERVER);
        TraceQueryService.SpanRecord upstream = new TraceQueryService.SpanRecord(
            "s2", "trace-1", "Adapter.openai", now, now.plusMillis(8), 8.0,
            true, "502", Map.of(), "s1", TraceQueryService.SpanRecord.KIND_CLIENT);
        TraceQueryService.TraceRecord trace = new TraceQueryService.TraceRecord(
            "trace-1", "gateway", List.of(entry, upstream), 10.0, now);

        recorder.record(trace);

        assertEquals(1.0, registry.get("trunkline_trace_errors_total")
            .tag("error_type", "upstream").counter().count());
    }

    private static TraceQueryService.TraceRecord trace(String traceId, String status, boolean error) {
        Instant now = Instant.now();
        TraceQueryService.SpanRecord span = new TraceQueryService.SpanRecord(
            "s1", traceId, "op", now, now.plusMillis(10), 10.0, error, status,
            Map.of(), null, TraceQueryService.SpanRecord.KIND_SERVER);
        return new TraceQueryService.TraceRecord(traceId, "gateway", List.of(span), 10.0, now);
    }
}
