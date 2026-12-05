package org.unreal.modelrouter.monitor.tracing.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.monitor.tracing.query.TraceQueryService;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 把链路记录导出成 Micrometer 指标（P9-5，上游 3.8.8 #1156 思路借鉴）。
 *
 * <p>入口 span 到达时才计数（子 span 可能先到），按 traceId 去重，同一条链路只记一次。
 * duration 开 {@code publishPercentileHistogram()}，Prometheus 才能算真 p95。</p>
 *
 * <ul>
 *   <li>{@code trunkline_trace_requests_total{service,operation,status}}</li>
 *   <li>{@code trunkline_trace_duration_seconds_bucket{service,operation}}</li>
 *   <li>{@code trunkline_trace_errors_total{service,operation,error_type}}</li>
 * </ul>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TraceMetricsRecorder {

    /** 已计数 traceId 上限；超了整体清空，宁可多计一次也不让集合无限膨胀。 */
    private static final int COUNTED_CAPACITY = 20_000;

    private static final String REQUESTS_TOTAL = "trunkline_trace_requests_total";
    private static final String DURATION = "trunkline_trace_duration_seconds";
    private static final String ERRORS_TOTAL = "trunkline_trace_errors_total";

    private final MeterRegistry meterRegistry;

    private final Set<String> countedTraceIds = ConcurrentHashMap.newKeySet();

    public void record(final TraceQueryService.TraceRecord trace) {
        if (trace == null) {
            return;
        }
        final TraceQueryService.SpanRecord entry = entrySpan(trace);
        if (entry == null || !countedTraceIds.add(trace.getTraceId())) {
            return;
        }
        if (countedTraceIds.size() > COUNTED_CAPACITY) {
            countedTraceIds.clear();
            countedTraceIds.add(trace.getTraceId());
        }

        final String service = trace.getServiceName() != null && !trace.getServiceName().isEmpty()
            ? trace.getServiceName() : "gateway";
        final String operation = entry.getOperationName() != null ? entry.getOperationName() : "unknown";
        final String status = statusOf(entry);

        Counter.builder(REQUESTS_TOTAL)
            .description("链路总数（按服务 / 操作 / 状态）")
            .tags("service", service, "operation", operation, "status", status)
            .register(meterRegistry)
            .increment();

        final double durationMillis = trace.getDuration() > 0 ? trace.getDuration() : entry.getDuration();
        if (durationMillis > 0) {
            Timer.builder(DURATION)
                .description("链路耗时（直方图，用于 p95）")
                .tags("service", service, "operation", operation)
                .publishPercentileHistogram()
                .register(meterRegistry)
                .record(Duration.ofNanos((long) (durationMillis * 1_000_000L)));
        }

        if (hasError(trace)) {
            final String errorType = errorType(trace, entry);
            Counter.builder(ERRORS_TOTAL)
                .description("异常链路数（按服务 / 操作 / 错误类型）")
                .tags("service", service, "operation", operation, "error_type", errorType)
                .register(meterRegistry)
                .increment();
            log.warn("trace.error trace_id={} service={} operation={} duration_ms={} status={} error_type={}",
                trace.getTraceId(), service, operation, Math.round(durationMillis), status, errorType);
        }
    }

    private static TraceQueryService.SpanRecord entrySpan(final TraceQueryService.TraceRecord trace) {
        for (TraceQueryService.SpanRecord span : trace.getSpans()) {
            final String parent = span.getParentSpanId();
            if (parent == null || parent.isEmpty()) {
                return span;
            }
        }
        return null;
    }

    private static String statusOf(final TraceQueryService.SpanRecord entry) {
        final String code = entry.getStatusCode();
        return code != null && !code.isEmpty() ? code : (entry.isError() ? "ERROR" : "OK");
    }

    private static boolean hasError(final TraceQueryService.TraceRecord trace) {
        for (TraceQueryService.SpanRecord span : trace.getSpans()) {
            if (span.isError()) {
                return true;
            }
        }
        return false;
    }

    /** HTTP 状态码归为 http_4xx/http_5xx；上游调用失败记 upstream，其余 internal。 */
    private static String errorType(final TraceQueryService.TraceRecord trace,
                                    final TraceQueryService.SpanRecord entry) {
        final String code = entry.getStatusCode();
        if (code != null && code.length() >= 3) {
            if (code.startsWith("4")) {
                return "http_4xx";
            }
            if (code.startsWith("5")) {
                return "http_5xx";
            }
        }
        for (TraceQueryService.SpanRecord span : trace.getSpans()) {
            if (span.isError() && TraceQueryService.SpanRecord.KIND_CLIENT.equals(span.getSpanKind())) {
                return "upstream";
            }
        }
        return "internal";
    }
}
