/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.jpa.entity.SecurityAuditEventEntity;
import org.unreal.modelrouter.persistence.jpa.repository.SecurityAuditEventRepository;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * P2 使用数据分析（方案 §3 P2）：复用现有审计数据，无新表、无新埋点。
 *
 * <p>数据源：{@code security_audit} 表中 type=SYSTEM_MAINTENANCE、resource_id=assistant
 * 的事件，metadata JSON 含 outcome / taskType / guardrailHit / firstTokenMs / promptFingerprint。
 * 命中率、未命中 TOP、guardrail 率、首字 P95 全部从这几个字段派生。</p>
 *
 * <p>只读：本服务不写任何数据；聚合在 boundedElastic 上跑（阻塞 JDBC）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantAnalyticsService {

    /** 单次扫描上限：审计量大时只取最近 N 条，避免拖垮看板首屏。 */
    private static final int MAX_SCAN = 2000;
    /** 未命中 TOP 展示条数。 */
    private static final int TOP_N = 5;

    private final SecurityAuditEventRepository repository;
    private final ObjectMapper mapper;

    public AssistantAnalyticsService(final SecurityAuditEventRepository repository,
                                     final ObjectMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    /** 分析结果 DTO（不可变，供 Controller 序列化）。 */
    public record Analytics(int total, int success, int noHit, int guardrailBlocked,
                            double hitRate, double guardrailRate, Long firstTokenP95Ms,
                            List<TopItem> topNoHitQuestions, List<TopItem> topPromptFingerprints,
                            String windowStart, String windowEnd) {
    }

    /** TOP 条目：label + 次数。未命中用 taskType 摘要（原文不入审计，只有指纹）。 */
    public record TopItem(String label, int count) {
    }

    /**
     * 按时间窗聚合（默认最近 30 天）。
     *
     * @param days 窗口天数，服务端夹到 [1, 90]
     */
    public Mono<Analytics> aggregate(final int days) {
        final int safeDays = Math.max(1, Math.min(90, days));
        final LocalDateTime end = LocalDateTime.now();
        final LocalDateTime start = end.minusDays(safeDays);
        return Mono.fromCallable(() -> doAggregate(start, end))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnError(e -> log.warn("助手使用分析聚合失败: {}", e.toString()))
                .onErrorReturn(empty(start, end));
    }

    private Analytics doAggregate(final LocalDateTime start, final LocalDateTime end) {
        final var page = repository.findByConditions(
                start, end, List.of(AuditEventType.SYSTEM_MAINTENANCE),
                null, "assistant", null, null, null, null,
                PageRequest.of(0, MAX_SCAN));
        final List<SecurityAuditEventEntity> events = page.getContent();

        int success = 0, noHit = 0, blocked = 0;
        final List<Long> firstTokens = new ArrayList<>();
        final Map<String, Integer> noHitQuestions = new TreeMap<>();
        final Map<String, Integer> fingerprints = new TreeMap<>();
        for (final SecurityAuditEventEntity e : events) {
            final JsonNode md = parseMetadata(e.getMetadata());
            final String outcome = text(md, "outcome", "");
            if (AssistantAuditService.OUTCOME_SUCCESS.equals(outcome)) {
                success++;
            } else if (AssistantAuditService.OUTCOME_NO_HIT.equals(outcome)) {
                noHit++;
                // 优先问题原文（noHit 审计附 120 字截断原文），老数据无原文回退 taskType
                final String label = text(md, "question", "");
                noHitQuestions.merge(label.isBlank() ? text(md, "taskType", "unknown") : label,
                        1, Integer::sum);
            } else if (AssistantAuditService.OUTCOME_GUARDRAIL_BLOCKED.equals(outcome)) {
                blocked++;
            }
            final long firstToken = longValue(md, "firstTokenMs");
            if (firstToken > 0) {
                firstTokens.add(firstToken);
            }
            final String fp = text(md, "promptFingerprint", "");
            if (!fp.isEmpty()) {
                fingerprints.merge(fp.substring(0, Math.min(12, fp.length())), 1, Integer::sum);
            }
        }
        firstTokens.sort(Comparator.naturalOrder());
        final Long p95 = firstTokens.isEmpty() ? null
                : firstTokens.get((int) Math.ceil(firstTokens.size() * 0.95) - 1);
        final int total = events.size();
        final double hitRate = total == 0 ? 0 : (success * 100.0 / total);
        final double guardrailRate = total == 0 ? 0 : (blocked * 100.0 / total);
        return new Analytics(total, success, noHit, blocked,
                round(hitRate), round(guardrailRate), p95,
                topOf(noHitQuestions), topOf(fingerprints),
                start.toString(), end.toString());
    }

    private List<TopItem> topOf(final Map<String, Integer> counts) {
        return counts.entrySet().stream()
                .sorted((a, b) -> {
                    final int cmp = Integer.compare(b.getValue(), a.getValue());
                    return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
                })
                .limit(TOP_N)
                .map(e -> new TopItem(e.getKey(), e.getValue()))
                .toList();
    }

    private JsonNode parseMetadata(final String raw) {
        if (raw == null || raw.isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(raw);
        } catch (final Exception e) {
            return mapper.createObjectNode();
        }
    }

    private static String text(final JsonNode node, final String field, final String fallback) {
        final JsonNode v = node == null ? null : node.get(field);
        return v != null && v.isValueNode() && !v.asText().isBlank() ? v.asText() : fallback;
    }

    private static long longValue(final JsonNode node, final String field) {
        final JsonNode v = node == null ? null : node.get(field);
        return v != null && v.isNumber() ? v.asLong() : 0L;
    }

    private static double round(final double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static Analytics empty(final LocalDateTime start, final LocalDateTime end) {
        return new Analytics(0, 0, 0, 0, 0, 0, null, List.of(), List.of(),
                start.toString(), end.toString());
    }
}
