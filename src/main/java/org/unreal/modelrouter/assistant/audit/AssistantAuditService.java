/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.audit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

/**
 * AI 助手审计入口（方案 §6.2）。
 *
 * <p><b>确定性序列化</b>：metadata 一律用 {@link TreeMap} 构造——代码事实
 * {@code entityMapper.dtoToEntity()} 用默认 ObjectMapper 序列化且全仓未配 key 排序，
 * HashMap 字节不稳定会破坏 B1 哈希链；TreeMap 在 assistant 侧即保证稳定，不改公共 mapper。</p>
 *
 * <p><b>落库入口</b>：显式注入 {@link ExtendedSecurityAuditService} 并调
 * {@code recordAuditEvent(AuditEvent)}（内部 persist() 是 private，不可直调）。
 * 不复用 {@code @Primary} 的 {@code SecurityAuditService}（那是 Enhanced 实现、绕过链分流）。</p>
 *
 * <p><b>零迁移</b>：不新增 AuditEventType，复用 SYSTEM_MAINTENANCE + action 区分；
 * additionalData 落既有 metadata 字段，不触哈希链字段集。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantAuditService {

    // ===== 五个 action（方案 §6.2）=====
    public static final String ACTION_QA = "ASSISTANT_QA";                       // A1 问答 + A6 影响解释
    public static final String ACTION_GENERATE_PROFILE = "ASSISTANT_GENERATE_PROFILE";
    public static final String ACTION_GENERATE_TEMPLATE = "ASSISTANT_GENERATE_TEMPLATE";
    public static final String ACTION_INSPECT = "ASSISTANT_INSPECT";
    public static final String ACTION_DIAGNOSE = "ASSISTANT_DIAGNOSE";

    // ===== outcome（成功/失败路径）=====
    public static final String OUTCOME_SUCCESS = "SUCCESS";
    public static final String OUTCOME_GUARDRAIL_BLOCKED = "GUARDRAIL_BLOCKED";
    public static final String OUTCOME_RATE_LIMITED = "RATE_LIMITED";
    public static final String OUTCOME_LLM_TIMEOUT = "LLM_TIMEOUT";
    public static final String OUTCOME_NO_HIT = "NO_HIT";

    private final ExtendedSecurityAuditService auditService;

    public AssistantAuditService(final ExtendedSecurityAuditService auditService) {
        this.auditService = auditService;
    }

    /** 记录一次 AI 任务（成功或失败路径通用）。 */
    public Mono<Void> record(final String actorId, final String action, final String taskType,
                             final String model, final int tokens, final long durationMs,
                             final boolean guardrailHit, final String outcome,
                             final List<String> citedKeys, final List<String> citedEntryIds,
                             final String prompt) {
        return recordInternal(actorId, action, taskType, model, tokens, durationMs,
                guardrailHit, outcome, citedKeys, citedEntryIds, prompt, null);
    }

    /**
     * 流式正常结束路径专用重载：额外记录首字响应时间（ms）。
     *
     * <p>保留原 11 参签名，其余调用点不受影响；无 chunk 路径传 null，不写该字段。</p>
     */
    public Mono<Void> record(final String actorId, final String action, final String taskType,
                             final String model, final int tokens, final long durationMs,
                             final boolean guardrailHit, final String outcome,
                             final List<String> citedKeys, final List<String> citedEntryIds,
                             final String prompt, final Long firstTokenMs) {
        return recordInternal(actorId, action, taskType, model, tokens, durationMs,
                guardrailHit, outcome, citedKeys, citedEntryIds, prompt, firstTokenMs);
    }

    private Mono<Void> recordInternal(final String actorId, final String action, final String taskType,
                                      final String model, final int tokens, final long durationMs,
                                      final boolean guardrailHit, final String outcome,
                                      final List<String> citedKeys, final List<String> citedEntryIds,
                                      final String prompt, final Long firstTokenMs) {
        final TreeMap<String, Object> md = new TreeMap<>();
        md.put("action", action);
        if (taskType != null) {
            md.put("taskType", taskType);
        }
        if (model != null) {
            md.put("model", model);
        }
        md.put("tokens", tokens);
        md.put("durationMs", durationMs);
        if (firstTokenMs != null) {
            md.put("firstTokenMs", firstTokenMs);
        }
        md.put("guardrailHit", guardrailHit);
        md.put("outcome", outcome);
        md.put("actorId", actorId == null ? "unknown" : actorId);
        md.put("citedKeys", citedKeys == null ? List.of() : List.copyOf(citedKeys));
        md.put("citedEntryIds", citedEntryIds == null ? List.of() : List.copyOf(citedEntryIds));
        // 只记摘要不记原文——避免敏感数据二次落库，同时满足出域范围可追溯
        md.put("promptFingerprint", fingerprint(prompt));
        // 未命中路径例外：附截断 120 字符的问题原文。「未命中 TOP」没有原文就没有排障价值
        // （曾只聚合 taskType，恒为 config-qa）；未命中问题多为无处落的关键词，敏感度最低。
        // 其余路径仍只存指纹（P2 使用分析 §10 口径）。
        if (OUTCOME_NO_HIT.equals(outcome) && prompt != null && !prompt.isBlank()) {
            md.put("question", prompt.length() > 120 ? prompt.substring(0, 120) + "…" : prompt);
        }

        final AuditEvent event = new AuditEvent();
        event.setId(UUID.randomUUID().toString());
        event.setType(AuditEventType.SYSTEM_MAINTENANCE);
        event.setUserId(actorId == null ? "unknown" : actorId);
        event.setResourceId("assistant");
        event.setAction(action);
        event.setDetails("AI assistant task: " + action + " / " + outcome);
        event.setSuccess(OUTCOME_SUCCESS.equals(outcome));
        event.setTimestamp(LocalDateTime.now());
        // 保持 TreeMap 顺序（不能用 Map.copyOf——它不保证迭代顺序，会破坏确定性序列化）。
        event.setMetadata(java.util.Collections.unmodifiableSortedMap(md));

        return auditService.recordAuditEvent(event)
                .onErrorResume(e -> {
                    log.warn("AI 审计落库失败（不影响主流程）: {}", e.toString());
                    return Mono.empty();
                });
    }

    /** sha256(脱敏后 prompt) 摘要，不含原文。 */
    static String fingerprint(final String prompt) {
        if (prompt == null) {
            return "";
        }
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(prompt.getBytes(StandardCharsets.UTF_8)));
        } catch (final Exception e) {
            return "";
        }
    }
}
