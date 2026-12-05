package org.unreal.modelrouter.monitor.tracing.query;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.monitor.tracing.exporter.TraceExporter;
import org.unreal.modelrouter.monitor.tracing.memory.TracingMemoryManager;
import org.unreal.modelrouter.monitor.tracing.memory.model.CachedTraceData;
import org.unreal.modelrouter.monitor.tracing.metrics.TraceMetricsRecorder;
import org.unreal.modelrouter.monitor.tracing.statistics.TraceStatisticsCalculator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class TraceQueryService {

    private final TracingMemoryManager memoryManager;
    private final TraceStatisticsCalculator statisticsCalculator;
    private final TraceExporter traceExporter;
    private final TraceArchiveService traceArchiveService;
    private final TraceMetricsRecorder traceMetricsRecorder;

    private final Map<String, TraceRecord> traceStore = new ConcurrentHashMap<>();
    private final Queue<TraceRecord> recentTraces = new ConcurrentLinkedQueue<>();
    private final AtomicLong traceCounter = new AtomicLong(0);

    /** 异常链路单独保留区：LRU 1000 条，与主存储淘汰互不影响（P9-4）。 */
    private final Map<String, TraceRecord> errorTraceStore = Collections.synchronizedMap(
        new LinkedHashMap<String, TraceRecord>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, TraceRecord> eldest) {
                return size() > MAX_ERROR_TRACES;
            }
        });

    private static final int MAX_STORED_TRACES = 10000;
    private static final int MAX_RECENT_TRACES = 1000;
    private static final int MAX_ERROR_TRACES = 1000;

    public Mono<TraceChain> getTraceChain(final String traceId) {
        return Mono.fromCallable(() -> {
            // P9-4：异常链路优先从保留区取，它在主存储里可能已被 1 万条普通链挤出
            TraceRecord trace = errorTraceStore.get(traceId);
            if (trace == null) {
                trace = traceStore.get(traceId);
            }
            if (trace == null) {
                CachedTraceData cachedData =
                    memoryManager.getCachedTraceData(traceId).block(org.unreal.modelrouter.common.util.ReactorTimeouts.BLOCK);
                if (cachedData != null) {
                    trace = convertFromCachedData(cachedData);
                }
            }
            if (trace == null && traceArchiveService != null) {
                // 内存都没有时再查归档；只有失败链路会被归档
                TraceChain archived = traceArchiveService.loadArchivedChain(traceId).orElse(null);
                if (archived != null) {
                    return archived;
                }
            }
            if (trace == null) {
                return null;
            }
            // 评审修复（中危）：trace 是存储中共享的同一实例，必须拷贝后再排序——
            // 原地 sort 会与 recordTraceSync 合并 span（遍历同一列表）并发冲突抛 CME
            List<SpanRecord> spans = new ArrayList<>(trace.getSpans());
            spans.sort(Comparator.comparing(SpanRecord::getStartTime));
            TraceChainStats stats = statisticsCalculator.calculateChainStats(spans);
            return new TraceChain(traceId, trace.getServiceName(), spans, stats, trace.getCreatedAt());
        }).doOnNext(chain -> {
            if (chain != null) {
                log.debug("查询到追踪链路: traceId={}, spans={}", traceId, chain.getSpans().size());
            } else {
                log.debug("未找到追踪链路: traceId={}", traceId);
            }
        })
        // X1: 链内 block() 必须在 boundedElastic 上执行，避免占用 Netty 事件循环线程
        .subscribeOn(Schedulers.boundedElastic());
    }

    public Flux<TraceSummary> searchTraces(final TraceSearchCriteria criteria) {
        return Flux.fromIterable(traceStore.values())
            .filter(trace -> matchesCriteria(trace, criteria))
            .map(this::createTraceSummary)
            .sort((a, b) -> b.getStartTime().compareTo(a.getStartTime()))
            .take(criteria.getLimit() > 0 ? criteria.getLimit() : 100);
    }

    public Mono<Map<String, Object>> searchTracesWithPagination(final TraceSearchCriteria criteria) {
        return Mono.fromCallable(() -> {
            List<TraceRecord> allTraces = traceStore.values().stream()
                .filter(trace -> matchesCriteria(trace, criteria))
                .sorted((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()))
                .collect(Collectors.toList());
            int total = allTraces.size();
            int page = Math.max(1, criteria.getPage());
            int size = Math.max(1, Math.min(100, criteria.getSize()));
            // 用 long 计算跳过量：page/size 即使被夹到 int 上限，(page-1)*size 仍可能溢出为负，
            // 导致 Stream.skip(负) 抛 IllegalArgumentException（清单 m-11）。
            long offset = (long) (page - 1) * size;
            List<TraceSummary> pageTraces = allTraces.stream()
                .skip(offset).limit(size).map(this::createTraceSummary).collect(Collectors.toList());
            Map<String, Object> result = new HashMap<>();
            result.put("traces", pageTraces);
            result.put("total", total);
            result.put("page", page);
            result.put("size", size);
            result.put("totalPages", (int) Math.ceil((double) total / size));
            return result;
        });
    }

    public Mono<TraceStatistics> getTraceStatistics(final long startTime, final long endTime) {
        return Mono.fromCallable(() -> statisticsCalculator.getTraceStatistics(traceStore, startTime, endTime));
    }

    /**
     * 获取时间范围内的原始追踪记录（供性能分析端点按小时分桶计算真实趋势）。
     *
     * @param startTime 开始时间戳（毫秒，含）
     * @param endTime   结束时间戳（毫秒，含）
     * @return 时间范围内的追踪记录列表
     */
    public Mono<List<TraceRecord>> getTracesInTimeRange(final long startTime, final long endTime) {
        return Mono.fromCallable(() -> {
            Instant start = Instant.ofEpochMilli(startTime);
            Instant end = Instant.ofEpochMilli(endTime);
            return traceStore.values().stream()
                .filter(trace -> !trace.getCreatedAt().isBefore(start) && !trace.getCreatedAt().isAfter(end))
                .collect(Collectors.toList());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * P9-6 错误三维度聚合（对齐上游 #1168）。
     *
     * <p>数据源为本副本内存追踪（普通区 + 异常保留区合并去重），只统计窗口内有错误 span 的链路。
     * operation 取入口 span 的可读操作名（P9-2），instance 取任一 span 的 {@code instance.id}，
     * client 取入口 span 的 {@code http.client_ip}；缺维度的链路不计入对应排行（不建 unknown 桶）。</p>
     *
     * <p>口径说明：byOperation 的错误数与 /api/exception/statistics 的 byOperation 同为「错误事件按操作聚合」，
     * 但本端点读内存 trace、后者读 exception_events 表，跨存储严格对账属真机联调项。</p>
     *
     * @param startTime    窗口开始（epoch 毫秒）
     * @param endTime      窗口结束（epoch 毫秒）
     * @param bucketMillis 错误趋势分桶宽度（毫秒）
     * @param operation    操作名过滤（模糊、忽略大小写，可空）
     * @param instance     上游实例过滤（模糊、忽略大小写，可空）
     * @param client       客户端过滤（模糊、忽略大小写，可空）
     * @return 三维度排行 + 错误趋势 + 过滤候选项
     */
    public Map<String, Object> errorAnalysis(final long startTime, final long endTime, final long bucketMillis,
                                             final String operation, final String instance, final String client) {
        final List<TraceRecord> window = allTraces().stream()
            .filter(trace -> {
                long createdAt = trace.getCreatedAt() == null ? 0L : trace.getCreatedAt().toEpochMilli();
                return createdAt >= startTime && createdAt <= endTime && !isSelfObservation(trace);
            })
            .collect(Collectors.toList());

        final List<TraceRecord> filtered = window.stream()
            .filter(trace -> matchesErrorFilters(trace, operation, instance, client))
            .collect(Collectors.toList());

        long errorTraces = 0L;
        final Map<String, long[]> byOperation = new LinkedHashMap<>();
        final Map<String, long[]> byInstance = new LinkedHashMap<>();
        final Map<String, long[]> byClient = new LinkedHashMap<>();

        for (final TraceRecord trace : filtered) {
            final boolean failed = hasErrorSpan(trace);
            if (failed) {
                errorTraces++;
            }
            final SpanRecord root = entrySpanOf(trace);
            if (root != null) {
                countInto(byOperation, root.getOperationName(), failed);
                final String ip = attributeOf(root, "http.client_ip");
                if (ip != null) {
                    countInto(byClient, ip, failed);
                }
            }
            final String instanceId = instanceOf(trace);
            if (instanceId != null) {
                countInto(byInstance, instanceId, failed);
            }
        }

        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalTraces", (long) filtered.size());
        result.put("errorTraces", errorTraces);
        result.put("errorRate", filtered.isEmpty() ? 0.0 : (double) errorTraces / filtered.size());
        result.put("byOperation", topRows(byOperation));
        result.put("byInstance", topRows(byInstance));
        result.put("byClient", topRows(byClient));
        result.put("errorTrend", buildErrorTrend(filtered, startTime, endTime, bucketMillis));
        result.put("filterOptions", filterOptionsOf(window));
        return result;
    }

    /** 普通区 + 异常保留区的全量视图（按 traceId 去重，异常区优先，P9-4 链路不被 1 万条挤出）。 */
    private List<TraceRecord> allTraces() {
        final Map<String, TraceRecord> merged = new LinkedHashMap<>();
        synchronized (errorTraceStore) {
            for (TraceRecord trace : errorTraceStore.values()) {
                merged.put(trace.getTraceId(), trace);
            }
        }
        for (TraceRecord trace : traceStore.values()) {
            merged.putIfAbsent(trace.getTraceId(), trace);
        }
        return new ArrayList<>(merged.values());
    }

    /** 追踪查询接口自身产生的链路不进统计，避免控制台刷新把排行刷成观测者自己。 */
    private static boolean isSelfObservation(final TraceRecord trace) {
        for (SpanRecord span : trace.getSpans()) {
            final String operation = span.getOperationName();
            if (operation != null && operation.contains("/api/tracing/")) {
                return true;
            }
        }
        return false;
    }

    /** 入口 span：P9-1 的 parentSpanId 为空者为入口，兼容历史数据回退到首条 span。 */
    private static SpanRecord entrySpanOf(final TraceRecord trace) {
        for (SpanRecord span : trace.getSpans()) {
            final String parent = span.getParentSpanId();
            if (parent == null || parent.isEmpty()) {
                return span;
            }
        }
        return trace.getSpans().isEmpty() ? null : trace.getSpans().get(0);
    }

    /** 链路选中的上游实例：instance.id 在实例选择/适配阶段写入，任一 span 命中即可。 */
    private static String instanceOf(final TraceRecord trace) {
        for (SpanRecord span : trace.getSpans()) {
            final String id = attributeOf(span, "instance.id");
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    /** 安全读取 span 属性：缺属性或值文本化为空时返回 null，调用方据此跳过该维度。 */
    private static String attributeOf(final SpanRecord span, final String key) {
        if (span == null || span.getAttributes() == null) {
            return null;
        }
        final Object value = span.getAttributes().get(key);
        if (value == null) {
            return null;
        }
        final String text = String.valueOf(value);
        return text.isEmpty() ? null : text;
    }

    private boolean matchesErrorFilters(final TraceRecord trace, final String operation,
                                        final String instance, final String client) {
        final SpanRecord root = entrySpanOf(trace);
        if (hasText(operation) && (root == null || !containsIgnoreCase(root.getOperationName(), operation))) {
            return false;
        }
        if (hasText(client)) {
            final String ip = root != null ? attributeOf(root, "http.client_ip") : null;
            if (ip == null || !containsIgnoreCase(ip, client)) {
                return false;
            }
        }
        if (hasText(instance)) {
            final String id = instanceOf(trace);
            if (id == null || !containsIgnoreCase(id, instance)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasText(final String value) {
        return value != null && !value.isEmpty();
    }

    private static boolean containsIgnoreCase(final String value, final String keyword) {
        return value != null && keyword != null && value.toLowerCase().contains(keyword.toLowerCase());
    }

    private static void countInto(final Map<String, long[]> target, final String key, final boolean failed) {
        if (!hasText(key)) {
            return;
        }
        final long[] counter = target.computeIfAbsent(key, k -> new long[2]);
        counter[0]++;
        if (failed) {
            counter[1]++;
        }
    }

    private static List<Map<String, Object>> topRows(final Map<String, long[]> source) {
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : source.entrySet()) {
            final long total = entry.getValue()[0];
            final long errors = entry.getValue()[1];
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", entry.getKey());
            row.put("totalCount", total);
            row.put("errorCount", errors);
            row.put("errorRate", total == 0 ? 0.0 : (double) errors / total);
            rows.add(row);
        }
        rows.sort((a, b) -> Long.compare((Long) b.get("errorCount"), (Long) a.get("errorCount")));
        return rows.size() > 10 ? new ArrayList<>(rows.subList(0, 10)) : rows;
    }

    private Map<String, List<String>> filterOptionsOf(final List<TraceRecord> traces) {
        final Set<String> operations = new LinkedHashSet<>();
        final Set<String> instances = new LinkedHashSet<>();
        final Set<String> clients = new LinkedHashSet<>();
        for (final TraceRecord trace : traces) {
            final SpanRecord root = entrySpanOf(trace);
            if (root != null && hasText(root.getOperationName())) {
                operations.add(root.getOperationName());
            }
            final String ip = root != null ? attributeOf(root, "http.client_ip") : null;
            if (ip != null) {
                clients.add(ip);
            }
            final String instanceId = instanceOf(trace);
            if (instanceId != null) {
                instances.add(instanceId);
            }
        }
        final Map<String, List<String>> options = new LinkedHashMap<>();
        options.put("operations", new ArrayList<>(operations));
        options.put("instances", new ArrayList<>(instances));
        options.put("clients", new ArrayList<>(clients));
        return options;
    }

    /** 错误趋势：按传入桶宽聚合，字段与 /performance/errors 一致，便于同口径对账。 */
    private static List<Map<String, Object>> buildErrorTrend(final List<TraceRecord> traces,
                                                             final long startTime, final long endTime,
                                                             final long bucketMillis) {
        final long width = Math.max(1L, bucketMillis);
        final int bucketCount = (int) Math.max(1L, Math.min(720L, (endTime - startTime) / width));
        final boolean withDate = bucketCount > 24;
        final List<Map<String, Object>> trend = new ArrayList<>();
        for (int i = 0; i < bucketCount; i++) {
            final long bucketStart = startTime + width * i;
            final java.time.LocalDateTime bucketTime = java.time.LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(bucketStart), java.time.ZoneId.systemDefault());
            final String pattern = withDate ? "MM-dd HH:mm" : "HH:mm";
            final Map<String, Object> point = new LinkedHashMap<>();
            point.put("timestamp", bucketStart);
            point.put("hour", bucketTime.format(java.time.format.DateTimeFormatter.ofPattern(pattern)));
            point.put("total", 0L);
            point.put("errorCount", 0L);
            point.put("errorRate", 0.0);
            trend.add(point);
        }
        for (TraceRecord trace : traces) {
            final long ts = trace.getCreatedAt() == null ? 0L : trace.getCreatedAt().toEpochMilli();
            final int index = (int) ((ts - startTime) / width);
            if (index < 0 || index >= bucketCount) {
                continue;
            }
            final Map<String, Object> point = trend.get(index);
            point.put("total", ((Number) point.get("total")).longValue() + 1);
            if (hasErrorSpan(trace)) {
                point.put("errorCount", ((Number) point.get("errorCount")).longValue() + 1);
            }
        }
        for (Map<String, Object> point : trend) {
            final long total = ((Number) point.get("total")).longValue();
            final long errors = ((Number) point.get("errorCount")).longValue();
            point.put("errorRate", total == 0 ? 0.0 : Math.round(errors * 10000.0 / total) / 100.0);
        }
        return trend;
    }

    public Flux<TraceSummary> getRecentTraces(final int limit) {
        return Flux.fromIterable(recentTraces)
            .takeLast(Math.min(limit, recentTraces.size()))
            .map(this::createTraceSummary)
            .sort((a, b) -> b.getStartTime().compareTo(a.getStartTime()));
    }

    public Mono<TraceExportResult> exportTraces(final TraceExportRequest request) {
        return Mono.fromCallable(() -> {
            List<TraceRecord> traces = new ArrayList<>(traceStore.values());
            return traceExporter.exportTraces(traces, request);
        });
    }

    public Mono<Void> recordTrace(final String traceId, final String serviceName,
                                 final List<SpanRecord> spans, final double duration) {
        return Mono.fromRunnable(() -> recordTraceSync(traceId, serviceName, spans, duration));
    }

    public void recordTraceSync(final String traceId, final String serviceName,
                                 final List<SpanRecord> spans, final double duration) {
        TraceRecord existingTrace = traceStore.get(traceId);
        TraceRecord trace;
        if (existingTrace != null) {
            List<SpanRecord> mergedSpans = new ArrayList<>(existingTrace.getSpans());
            Set<String> existingSpanIds = mergedSpans.stream().map(SpanRecord::getSpanId).collect(Collectors.toSet());
            for (SpanRecord newSpan : spans) {
                if (!existingSpanIds.contains(newSpan.getSpanId())) {
                    mergedSpans.add(newSpan);
                }
            }
            double totalDuration = Math.max(existingTrace.getDuration(), duration);
            // P9-1：入口服务名优先。子 span 由选实例/适配器回调补录时传入的 serviceName
            // 不能覆盖首条入口 span 落库时的服务名，否则一条链会被拆成两个服务。
            String entryServiceName = existingTrace.getServiceName() != null
                    && !existingTrace.getServiceName().isBlank()
                    ? existingTrace.getServiceName() : serviceName;
            trace = new TraceRecord(traceId, entryServiceName, mergedSpans, totalDuration, existingTrace.getCreatedAt());
        } else {
            trace = new TraceRecord(traceId, serviceName, spans, duration, Instant.now());
        }
        traceStore.put(traceId, trace);
        // P9-4：失败链路额外进保留区并异步归档；归档失败只记日志，不影响主链路
        if (hasErrorSpan(trace) && traceArchiveService != null) {
            errorTraceStore.put(traceId, trace);
            traceArchiveService.archiveAsync(trace);
        }
        // P9-5：唯一指标聚合点，TraceMetricsRecorder 按 traceId 去重，父子 span 不会重复计数
        if (traceMetricsRecorder != null) {
            traceMetricsRecorder.record(trace);
        }
        if (existingTrace == null) {
            recentTraces.offer(trace);
            traceCounter.incrementAndGet();
        } else {
            recentTraces.remove(existingTrace);
            recentTraces.offer(trace);
        }
        if (traceStore.size() > MAX_STORED_TRACES) {
            String oldestTraceId = traceStore.values().stream()
                .min(Comparator.comparing(TraceRecord::getCreatedAt))
                .map(TraceRecord::getTraceId).orElse(null);
            if (oldestTraceId != null) {
                traceStore.remove(oldestTraceId);
            }
        }
        if (recentTraces.size() > MAX_RECENT_TRACES) {
            recentTraces.poll();
        }
    }

    public Mono<List<Map<String, Object>>> getServiceStatistics() {
        return Mono.fromCallable(() -> statisticsCalculator.getServiceStatistics(traceStore));
    }

    public Mono<Long> cleanupExpiredTraces(final long maxAgeMillis) {
        // 兜底：非正数会让 Instant.now().minusMillis(负) 把 cutoff 推到未来，
        // 进而 removeIf 清空 traceStore/recentTraces。宁可不清理，也绝不误删全量数据。
        if (maxAgeMillis <= 0) {
            log.warn("拒绝非法的追踪清理窗口 maxAgeMillis={}，本次不清理任何数据", maxAgeMillis);
            return Mono.just(0L);
        }
        return Mono.fromCallable(() -> {
            Instant cutoff = Instant.now().minusMillis(maxAgeMillis);
            long removedCount = traceStore.entrySet().stream()
                .filter(entry -> entry.getValue().getCreatedAt().isBefore(cutoff)).count();
            traceStore.entrySet().removeIf(entry -> entry.getValue().getCreatedAt().isBefore(cutoff));
            // 评审修复（中危）：errorTraceStore 是 synchronizedMap(LRU accessOrder=true)，
            // 迭代/批量操作必须手动 synchronized（getTraceChain/allTraces 均已加锁），
            // 否则与并发读（access-order get 会改链表结构）互踩抛 CME 或损坏 LRU 链
            synchronized (errorTraceStore) {
                errorTraceStore.entrySet().removeIf(entry ->
                        entry.getValue().getCreatedAt().isBefore(cutoff));
            }
            recentTraces.removeIf(trace -> trace.getCreatedAt().isBefore(cutoff));
            log.info("清理过期追踪数据: 移除 {} 条记录", removedCount);
            return removedCount;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private boolean matchesCriteria(final TraceRecord trace, final TraceSearchCriteria criteria) {
        if (criteria.getStartTime() != null && trace.getCreatedAt().isBefore(criteria.getStartTime())) return false;
        if (criteria.getEndTime() != null && trace.getCreatedAt().isAfter(criteria.getEndTime())) return false;
        if (criteria.getServiceName() != null
                && !criteria.getServiceName().equals(trace.getServiceName())) return false;
        if (criteria.getTraceId() != null
                && !trace.getTraceId().contains(criteria.getTraceId())) return false;
        if (criteria.getOperationName() != null) {
            boolean hasOperation = trace.getSpans().stream()
                    .anyMatch(span -> criteria.getOperationName().equals(span.getOperationName()));
            if (!hasOperation) return false;
        }
        if (criteria.getMinDuration() > 0 && trace.getDuration() < criteria.getMinDuration()) return false;
        if (criteria.getMaxDuration() > 0 && trace.getDuration() > criteria.getMaxDuration()) return false;
        if (criteria.getHasError() != null) {
            boolean hasError = trace.getSpans().stream().anyMatch(SpanRecord::isError);
            if (!criteria.getHasError().equals(hasError)) return false;
        }
        return true;
    }

    private TraceSummary createTraceSummary(final TraceRecord trace) {
        SpanRecord rootSpan = trace.getSpans().stream()
                .min(Comparator.comparing(SpanRecord::getStartTime)).orElse(null);
        boolean hasError = trace.getSpans().stream().anyMatch(SpanRecord::isError);
        return new TraceSummary(trace.getTraceId(), trace.getServiceName(),
            rootSpan != null ? rootSpan.getOperationName() : "unknown",
            trace.getDuration(), trace.getSpans().size(), hasError, trace.getCreatedAt(),
            extractApiPath(rootSpan), buildNodePath(trace.getSpans()));
    }

    /**
     * 提取 API 路径（v3.5 Trunkline「链路追踪」列表列）。
     *
     * <p>取 root span 的 {@code http.target} 属性（OTel 语义约定的请求路径），
     * 无该属性时返回 {@code null}，前端显示 {@code -}。</p>
     */
    private static String extractApiPath(final SpanRecord rootSpan) {
        if (rootSpan == null || rootSpan.getAttributes() == null) {
            return null;
        }
        final Object target = rootSpan.getAttributes().get("http.target");
        if (target == null) {
            return null;
        }
        final String path = String.valueOf(target);
        return path.isBlank() ? null : path;
    }

    /**
     * 构造「经过节点」链（v3.5 Trunkline「链路追踪」列表列）。
     *
     * <p>按 span 开始时间排序，取各 span 的 {@code operationName} 并<b>去重</b>（保留首次出现），
     * 再用 {@code →} 连接，得到 {@code Trunkline → OpenAI} 这样的可读链路。
     * 去重是必要的：同一次上游调用会产生多个同名 span（如重试 / 流式分片）。</p>
     *
     * <p>节点名做长度截断，避免超长 operationName 撑爆列表；总长上限 200 字符。</p>
     */
    private static String buildNodePath(final List<SpanRecord> spans) {
        if (spans == null || spans.isEmpty()) {
            return null;
        }
        final List<String> nodes = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();
        spans.stream()
                .sorted(Comparator.comparing(SpanRecord::getStartTime))
                .map(SpanRecord::getOperationName)
                .filter(name -> name != null && !name.isBlank())
                .forEach(name -> {
                    final String trimmed = name.length() > 40 ? name.substring(0, 40) + "…" : name;
                    if (seen.add(trimmed)) {
                        nodes.add(trimmed);
                    }
                });
        if (nodes.isEmpty()) {
            return null;
        }
        final String joined = String.join(" → ", nodes);
        return joined.length() > 200 ? joined.substring(0, 200) + "…" : joined;
    }

    /** 链路上任一 span 失败即视为异常链路（P9-4）。 */
    private static boolean hasErrorSpan(final TraceRecord trace) {
        return trace != null && trace.getSpans().stream().anyMatch(SpanRecord::isError);
    }

    private TraceRecord convertFromCachedData(final CachedTraceData cachedData) {
        SpanRecord span = new SpanRecord(cachedData.getSpanId(), cachedData.getTraceId(),
            "cached-operation", cachedData.getTimestamp(),
            cachedData.getTimestamp().plusMillis(100),
            100.0, false, "200", new HashMap<>());
        return new TraceRecord(cachedData.getTraceId(), "cached-service",
                List.of(span), 100.0, cachedData.getTimestamp());
    }

    public static class TraceRecord {
        private final String traceId;
        private final String serviceName;
        private final List<SpanRecord> spans;
        private final double duration;
        private final Instant createdAt;
        public TraceRecord(String traceId, String serviceName,
                           List<SpanRecord> spans, double duration, Instant createdAt) {
            this.traceId = traceId;
            this.serviceName = serviceName;
            this.spans = spans;
            this.duration = duration;
            this.createdAt = createdAt;
        }
        public String getTraceId() { return traceId; }
        public String getServiceName() { return serviceName; }
        public List<SpanRecord> getSpans() { return spans; }
        public double getDuration() { return duration; }
        public Instant getCreatedAt() { return createdAt; }
    }

    public static class SpanRecord {
        private final String spanId; private final String traceId; private final String operationName;
        private final Instant startTime; private final Instant endTime; private final double duration;
        private final boolean error; private final String statusCode; private final Map<String, Object> attributes;

        /** 父 span 标识：入口 span 为 null，子 span 指向发起它的 span（P9-1）。 */
        private final String parentSpanId;

        /** span 类型：SERVER（入口）/ INTERNAL（网关内部）/ CLIENT（上游调用）。 */
        public static final String KIND_SERVER = "SERVER";
        public static final String KIND_INTERNAL = "INTERNAL";
        public static final String KIND_CLIENT = "CLIENT";

        private final String spanKind;

        public SpanRecord(String spanId, String traceId, String operationName, Instant startTime, Instant endTime,
                         double duration, boolean error, String statusCode, Map<String, Object> attributes,
                         String parentSpanId, String spanKind) {
            this.spanId = spanId; this.traceId = traceId; this.operationName = operationName;
            this.startTime = startTime; this.endTime = endTime; this.duration = duration;
            this.error = error; this.statusCode = statusCode; this.attributes = attributes;
            this.parentSpanId = parentSpanId;
            this.spanKind = spanKind != null ? spanKind : KIND_INTERNAL;
        }

        /** 兼容构造：有父 span 但未指定类型时按网关内部处理。 */
        public SpanRecord(String spanId, String traceId, String operationName, Instant startTime, Instant endTime,
                         double duration, boolean error, String statusCode, Map<String, Object> attributes,
                         String parentSpanId) {
            this(spanId, traceId, operationName, startTime, endTime, duration, error, statusCode, attributes,
                 parentSpanId, KIND_INTERNAL);
        }

        /** 兼容构造：未传父 span 的记录按入口 SERVER span 处理。 */
        public SpanRecord(String spanId, String traceId, String operationName, Instant startTime, Instant endTime,
                         double duration, boolean error, String statusCode, Map<String, Object> attributes) {
            this(spanId, traceId, operationName, startTime, endTime, duration, error, statusCode, attributes,
                 null, KIND_SERVER);
        }

        public String getSpanId() { return spanId; }
        public String getTraceId() { return traceId; }
        public String getOperationName() { return operationName; }
        public Instant getStartTime() { return startTime; }
        public Instant getEndTime() { return endTime; }
        public double getDuration() { return duration; }
        public boolean isError() { return error; }
        public String getStatusCode() { return statusCode; }
        public Map<String, Object> getAttributes() { return attributes; }
        public String getParentSpanId() { return parentSpanId; }
        public String getSpanKind() { return spanKind; }
    }

    public static class TraceChain {
        private final String traceId;
        private final String serviceName;
        private final List<SpanRecord> spans;
        private final TraceChainStats stats;
        private final Instant startTime;
        public TraceChain(String traceId, String serviceName,
                          List<SpanRecord> spans, TraceChainStats stats, Instant startTime) {
            this.traceId = traceId;
            this.serviceName = serviceName;
            this.spans = spans;
            this.stats = stats;
            this.startTime = startTime;
        }
        public String getTraceId() { return traceId; }
        public String getServiceName() { return serviceName; }
        public List<SpanRecord> getSpans() { return spans; }
        public TraceChainStats getStats() { return stats; }
        public Instant getStartTime() { return startTime; }
    }

    public static class TraceChainStats {
        private final int totalSpans;
        private final double totalDuration;
        private final double avgDuration;
        private final double maxDuration;
        private final long errorCount;
        private final int depth;
        public TraceChainStats(int totalSpans, double totalDuration,
                              double avgDuration, double maxDuration,
                              long errorCount, int depth) {
            this.totalSpans = totalSpans;
            this.totalDuration = totalDuration;
            this.avgDuration = avgDuration;
            this.maxDuration = maxDuration;
            this.errorCount = errorCount;
            this.depth = depth;
        }
        public int getTotalSpans() { return totalSpans; }
        public double getTotalDuration() { return totalDuration; }
        public double getAvgDuration() { return avgDuration; }
        public double getMaxDuration() { return maxDuration; }
        public long getErrorCount() { return errorCount; }
        public int getDepth() { return depth; }
    }

    public static class TraceSummary {
        private final String traceId;
        private final String serviceName;
        private final String operationName;
        private final double duration;
        private final int spanCount;
        private final boolean hasError;
        private final Instant startTime;
        /** API 路径（v3.5 Trunkline）：取 root span 的 {@code http.target} 属性，如 {@code /v1/chat/completions} */
        private final String apiPath;
        /** 经过节点（v3.5 Trunkline）：按时间序去重后的节点名，以 {@code →} 连接，如 {@code Trunkline → OpenAI} */
        private final String nodePath;
        public TraceSummary(String traceId, String serviceName, String operationName,
                           double duration, int spanCount, boolean hasError, Instant startTime) {
            this(traceId, serviceName, operationName, duration, spanCount, hasError, startTime, null, null);
        }
        public TraceSummary(String traceId, String serviceName, String operationName,
                           double duration, int spanCount, boolean hasError, Instant startTime,
                           String apiPath, String nodePath) {
            this.traceId = traceId;
            this.serviceName = serviceName;
            this.operationName = operationName;
            this.duration = duration;
            this.spanCount = spanCount;
            this.hasError = hasError;
            this.startTime = startTime;
            this.apiPath = apiPath;
            this.nodePath = nodePath;
        }
        public String getTraceId() { return traceId; }
        public String getServiceName() { return serviceName; }
        public String getOperationName() { return operationName; }
        public double getDuration() { return duration; }
        public int getSpanCount() { return spanCount; }
        public boolean isHasError() { return hasError; }
        public Instant getStartTime() { return startTime; }
        public String getApiPath() { return apiPath; }
        public String getNodePath() { return nodePath; }
    }

    public static class TraceSearchCriteria {
        private Instant startTime; private Instant endTime; private String serviceName; private String operationName;
        private String traceId; private double minDuration; private double maxDuration; private Boolean hasError;
        private int limit = 100; private int page = 1; private int size = 20;
        public Instant getStartTime() { return startTime; }
        public void setStartTime(Instant startTime) { this.startTime = startTime; }
        public Instant getEndTime() { return endTime; }
        public void setEndTime(Instant endTime) { this.endTime = endTime; }
        public String getServiceName() { return serviceName; }
        public void setServiceName(String serviceName) { this.serviceName = serviceName; }
        public String getOperationName() { return operationName; }
        public void setOperationName(String operationName) { this.operationName = operationName; }
        public String getTraceId() { return traceId; }
        public void setTraceId(String traceId) { this.traceId = traceId; }
        public double getMinDuration() { return minDuration; }
        public void setMinDuration(double minDuration) { this.minDuration = minDuration; }
        public double getMaxDuration() { return maxDuration; }
        public void setMaxDuration(double maxDuration) { this.maxDuration = maxDuration; }
        public Boolean getHasError() { return hasError; }
        public void setHasError(Boolean hasError) { this.hasError = hasError; }
        public int getLimit() { return limit; }
        public void setLimit(int limit) { this.limit = limit; }
        public int getPage() { return page; }
        public void setPage(int page) { this.page = page; }
        public int getSize() { return size; }
        public void setSize(int size) { this.size = size; }
    }

    public static class TraceStatistics {
        private final long totalTraces; private final long totalSpans; private final long successfulTraces;
        private final long errorTraces; private final double avgDuration; private final double maxDuration;
        private final double minDuration; private final Map<String, Long> serviceStats;
        private final Map<String, Long> operationStats; private final Map<String, Long> statusStats;
        private final Instant startTime; private final Instant endTime;
        public TraceStatistics(long totalTraces, long totalSpans, long successfulTraces, long errorTraces,
                              double avgDuration, double maxDuration, double minDuration,
                              Map<String, Long> serviceStats, Map<String, Long> operationStats,
                              Map<String, Long> statusStats, Instant startTime, Instant endTime) {
            this.totalTraces = totalTraces; this.totalSpans = totalSpans; this.successfulTraces = successfulTraces;
            this.errorTraces = errorTraces; this.avgDuration = avgDuration; this.maxDuration = maxDuration;
            this.minDuration = minDuration; this.serviceStats = serviceStats; this.operationStats = operationStats;
            this.statusStats = statusStats; this.startTime = startTime; this.endTime = endTime;
        }
        public long getTotalTraces() { return totalTraces; }
        public long getTotalSpans() { return totalSpans; }
        public long getSuccessfulTraces() { return successfulTraces; }
        public long getErrorTraces() { return errorTraces; }
        public double getAvgDuration() { return avgDuration; }
        public double getMaxDuration() { return maxDuration; }
        public double getMinDuration() { return minDuration; }
        public Map<String, Long> getServiceStats() { return serviceStats; }
        public Map<String, Long> getOperationStats() { return operationStats; }
        public Map<String, Long> getStatusStats() { return statusStats; }
        public Instant getStartTime() { return startTime; }
        public Instant getEndTime() { return endTime; }
    }

    public static class TraceExportRequest {
        private final Instant startTime;
        private final Instant endTime;
        private final String format;
        private final int maxRecords;
        public TraceExportRequest(Instant startTime, Instant endTime,
                                 String format, int maxRecords) {
            this.startTime = startTime;
            this.endTime = endTime;
            this.format = format;
            this.maxRecords = maxRecords;
        }
        public Instant getStartTime() { return startTime; }
        public Instant getEndTime() { return endTime; }
        public String getFormat() { return format; }
        public int getMaxRecords() { return maxRecords; }
    }

    public static class TraceExportResult {
        private final int recordCount;
        private final String format;
        private final String data;
        private final Instant startTime;
        private final Instant endTime;
        private final Instant exportedAt;
        public TraceExportResult(int recordCount, String format, String data,
                                Instant startTime, Instant endTime, Instant exportedAt) {
            this.recordCount = recordCount;
            this.format = format;
            this.data = data;
            this.startTime = startTime;
            this.endTime = endTime;
            this.exportedAt = exportedAt;
        }
        public int getRecordCount() { return recordCount; }
        public String getFormat() { return format; }
        public String getData() { return data; }
        public Instant getStartTime() { return startTime; }
        public Instant getEndTime() { return endTime; }
        public Instant getExportedAt() { return exportedAt; }
    }
}