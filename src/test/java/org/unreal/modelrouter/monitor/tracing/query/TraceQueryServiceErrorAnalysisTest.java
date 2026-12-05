/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.tracing.query;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.monitor.tracing.query.TraceQueryService.SpanRecord;
import org.unreal.modelrouter.monitor.tracing.query.TraceQueryService.TraceRecord;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P9-6 错误三维度聚合：byOperation / byInstance / byClient + errorTrend + filterOptions。
 *
 * <p>直接把已知 trace 注入内存存储，验证维度取值来自 P9-1 入口 span 判定与 span 属性提取，
 * 并校验过滤条件可组合、缺属性不建 unknown 桶、异常保留区链路不漏统计。</p>
 */
@DisplayName("P9-6 错误三维度聚合")
class TraceQueryServiceErrorAnalysisTest {

    private static final Instant BASE = Instant.parse("2026-12-04T10:00:00Z");
    private static final long START = BASE.toEpochMilli() - 3_600_000L;
    private static final long END = BASE.toEpochMilli();
    private static final long BUCKET = 3_600_000L;

    @Test
    @DisplayName("三维度聚合：按入口 operation、span 的 instance.id 与 http.client_ip 计数")
    void aggregatesThreeDimensions() throws Exception {
        TraceQueryService service = newService();
        seed(service, "t1", "config.instance.update", "10.0.0.1", "inst-a", true, BASE.minusSeconds(60));
        seed(service, "t2", "config.instance.update", "10.0.0.2", "inst-a", true, BASE.minusSeconds(30));
        // 成功链路也进总数字段，但 errorCount 为 0
        seed(service, "t3", "config.instance.update", "10.0.0.2", "inst-b", false, BASE.minusSeconds(10));
        // 另一操作 + 另一客户端 + 另一实例
        seed(service, "t4", "apikey.rotate", "10.0.0.3", "inst-b", true, BASE.minusSeconds(5));

        Map<String, Object> result = service.errorAnalysis(START, END, BUCKET, null, null, null);

        assertEquals(4L, result.get("totalTraces"));
        assertEquals(3L, result.get("errorTraces"));

        List<Map<String, Object>> operations = rows(result, "byOperation");
        assertEquals(2L, errorCount(operations, "config.instance.update"));
        assertEquals(1L, errorCount(operations, "apikey.rotate"));
        assertEquals(3L, totalCount(operations, "config.instance.update"));

        List<Map<String, Object>> instances = rows(result, "byInstance");
        assertEquals(2L, errorCount(instances, "inst-a"));
        assertEquals(1L, errorCount(instances, "inst-b"));

        List<Map<String, Object>> clients = rows(result, "byClient");
        assertEquals(1L, errorCount(clients, "10.0.0.1"));
        assertEquals(1L, errorCount(clients, "10.0.0.2"), "两笔同客户端请求只有一笔失败");
        assertEquals(2L, totalCount(clients, "10.0.0.2"));
        assertEquals(1L, errorCount(clients, "10.0.0.3"));
    }

    @Test
    @DisplayName("三个过滤条件可组合，且过滤候选项取自未过滤窗口")
    void filtersCombineAndOptionsFromFullWindow() throws Exception {
        TraceQueryService service = newService();
        seed(service, "t1", "config.instance.update", "10.0.0.1", "inst-a", true, BASE.minusSeconds(60));
        seed(service, "t2", "apikey.rotate", "10.0.0.2", "inst-b", true, BASE.minusSeconds(30));

        Map<String, Object> result = service.errorAnalysis(
            START, END, BUCKET, "CONFIG.INSTANCE", "inst-a", "10.0.0.1");

        assertEquals(1L, result.get("totalTraces"));
        assertEquals(1L, rows(result, "byOperation").size());
        assertEquals("config.instance.update", rows(result, "byOperation").get(0).get("name"));

        @SuppressWarnings("unchecked")
        Map<String, List<String>> options = (Map<String, List<String>>) result.get("filterOptions");
        assertEquals(2, options.get("operations").size(), "候选项须覆盖未过滤的全窗口");
        assertEquals(2, options.get("instances").size());
        assertEquals(2, options.get("clients").size());
    }

    @Test
    @DisplayName("缺 http.client_ip / instance.id 的链路不进对应维度，不建 unknown 桶")
    void missingAttributesDoNotCreateUnknownBuckets() throws Exception {
        TraceQueryService service = newService();
        seed(service, "t1", "gateway.request", null, null, true, BASE.minusSeconds(10));

        Map<String, Object> result = service.errorAnalysis(START, END, BUCKET, null, null, null);

        assertEquals(1L, result.get("errorTraces"));
        assertEquals(1L, rows(result, "byOperation").size(), "operation 恒有，仍可统计");
        assertTrue(rows(result, "byClient").isEmpty(), "无 IP 不建 unknown 桶");
        assertTrue(rows(result, "byInstance").isEmpty(), "无实例不建 unknown 桶");
    }

    @Test
    @DisplayName("观测者自身的追踪查询链路被排除")
    void selfObservationIsExcluded() throws Exception {
        TraceQueryService service = newService();
        seed(service, "t1", "GET /api/tracing/query/search", "10.0.0.1", "inst-a", true, BASE.minusSeconds(10));
        seed(service, "t2", "chat.process", "10.0.0.2", "inst-a", true, BASE.minusSeconds(5));

        Map<String, Object> result = service.errorAnalysis(START, END, BUCKET, null, null, null);

        assertEquals(1L, result.get("totalTraces"));
        assertEquals("chat.process", rows(result, "byOperation").get(0).get("name"));
    }

    @Test
    @DisplayName("异常保留区链路纳入统计，错误趋势按桶聚合且与 errorTraces 对账")
    void errorTraceStoreIncludedAndTrendReconciles() throws Exception {
        TraceQueryService service = newService();
        // 只放进异常保留区：模拟已被 1 万条普通链挤出 traceStore 的失败链
        TraceRecord errorTrace = buildTrace("t-archived", "chat.process", "10.0.0.9", "inst-c",
            true, BASE.minusSeconds(20));
        put(service, "errorTraceStore", "t-archived", errorTrace);
        seed(service, "t-normal", "chat.process", "10.0.0.1", "inst-a", true, BASE.minusSeconds(10));

        Map<String, Object> result = service.errorAnalysis(START, END, BUCKET, null, null, null);

        assertEquals(2L, result.get("errorTraces"), "异常保留区链路不能被漏掉");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> trend = (List<Map<String, Object>>) result.get("errorTrend");
        assertEquals(1, trend.size(), "1 小时窗口按 1 小时桶应为 1 桶");
        long trendErrors = trend.stream()
            .mapToLong(p -> ((Number) p.get("errorCount")).longValue())
            .sum();
        assertEquals(result.get("errorTraces"), trendErrors, "趋势错误数须与 errorTraces 同口径");
        assertEquals(100.0, (Double) trend.get(0).get("errorRate"), 0.001);
    }

    @Test
    @DisplayName("窗口外链路被排除")
    void outOfWindowIsExcluded() throws Exception {
        TraceQueryService service = newService();
        seed(service, "old", "chat.process", "10.0.0.1", "inst-a", true, BASE.minusSeconds(7200));

        Map<String, Object> result = service.errorAnalysis(START, END, BUCKET, null, null, null);

        assertEquals(0L, result.get("totalTraces"));
        assertEquals(0L, result.get("errorTraces"));
    }

    private static TraceQueryService newService() {
        return new TraceQueryService(null, null, null, null, null);
    }

    private static void seed(final TraceQueryService service, final String traceId, final String operation,
                             final String clientIp, final String instanceId, final boolean error,
                             final Instant createdAt) throws Exception {
        put(service, "traceStore", traceId, buildTrace(traceId, operation, clientIp, instanceId, error, createdAt));
    }

    private static TraceRecord buildTrace(final String traceId, final String operation, final String clientIp,
                                          final String instanceId, final boolean error, final Instant createdAt) {
        Map<String, Object> rootAttributes = new HashMap<>();
        if (clientIp != null) {
            rootAttributes.put("http.client_ip", clientIp);
        }
        SpanRecord root = new SpanRecord("root-" + traceId, traceId, operation, createdAt,
            createdAt.plusMillis(10), 10.0, error, error ? "500" : "200",
            rootAttributes, null, SpanRecord.KIND_SERVER);
        List<SpanRecord> spans = new ArrayList<>();
        spans.add(root);
        if (instanceId != null) {
            Map<String, Object> childAttributes = new HashMap<>();
            childAttributes.put("instance.id", instanceId);
            spans.add(new SpanRecord("child-" + traceId, traceId, "backend.call", createdAt,
                createdAt.plusMillis(5), 5.0, false, "OK", childAttributes,
                root.getSpanId(), SpanRecord.KIND_CLIENT));
        }
        return new TraceRecord(traceId, "gateway", spans, 10.0, createdAt);
    }

    @SuppressWarnings("unchecked")
    private static void put(final TraceQueryService service, final String fieldName,
                            final String traceId, final TraceRecord record) throws Exception {
        Field field = TraceQueryService.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        ((Map<String, TraceRecord>) field.get(service)).put(traceId, record);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(final Map<String, Object> result, final String key) {
        return (List<Map<String, Object>>) result.get(key);
    }

    private static long errorCount(final List<Map<String, Object>> rows, final String name) {
        return rows.stream()
            .filter(row -> name.equals(row.get("name")))
            .mapToLong(row -> ((Number) row.get("errorCount")).longValue())
            .sum();
    }

    private static long totalCount(final List<Map<String, Object>> rows, final String name) {
        return rows.stream()
            .filter(row -> name.equals(row.get("name")))
            .mapToLong(row -> ((Number) row.get("totalCount")).longValue())
            .sum();
    }
}
