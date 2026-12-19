/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.core;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.assistant.audit.AssistantAuditService;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;
import org.unreal.modelrouter.assistant.guardrail.AssistantGuardrail;
import org.unreal.modelrouter.assistant.llm.AssistantLlmClient;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeHit;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;
import org.unreal.modelrouter.auth.sanitization.SanitizationService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.util.List;
import java.util.Map;

/**
 * AI 助手编排层（方案 §3.1 / §4 T-A1 / T-A6）——只读问答与解释。
 *
 * <p><b>只读铁律</b>：本类不持有任何写服务引用，编译期保证 A1/A6 无法写配置。
 * 链路：检索（含角色过滤）→ 白名单运行时事实 → 脱敏 → prompt → LLM →
 * chunk 级 guardrail → 审计。无命中/越界/超时均 fail-soft 走兜底文案。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantOrchestrator {

    /** 兜底文案（fail-soft，不误导用户以为 AI 已执行）。 */
    private static final String FALLBACK_LLM = "AI 助手暂不可用。请稍后重试，或到对应配置页手工查看与修改。";
    private static final String FALLBACK_NO_HIT = "知识库未覆盖该问题。建议换个说法（如直接说配置键名或功能名），或到对应功能页查看。";
    /** 空流兜底：LLM 流正常结束但零正文（典型：推理模型把输出预算全耗在思考上）。 */
    private static final String FALLBACK_EMPTY_STREAM =
            "AI 本次没有返回有效回答（模型的思考过程可能占满了输出预算）。请重试一次；"
                    + "若持续出现，请管理员在 AI 助手配置里调大 qa-max-output-tokens。";

    /** 进入 Prompt 的知识单元数硬上限：每个单元正文数千字符，超量 Prompt 直接拖垮首字延迟。 */
    private static final int MAX_PROMPT_UNITS = 5;

    private final KnowledgeRetriever retriever;
    private final AssistantLlmClient llm;
    private final AssistantGuardrail guardrail;
    private final AssistantAuditService audit;
    private final AssistantConfigService config;
    private final SavingsConfigService savings;
    private final SanitizationService sanitization;

    public AssistantOrchestrator(final KnowledgeRetriever retriever,
                                 final AssistantLlmClient llm,
                                 final AssistantGuardrail guardrail,
                                 final AssistantAuditService audit,
                                 final AssistantConfigService config,
                                 final SavingsConfigService savings,
                                 final SanitizationService sanitization) {
        this.retriever = retriever;
        this.llm = llm;
        this.guardrail = guardrail;
        this.audit = audit;
        this.config = config;
        this.savings = savings;
        this.sanitization = sanitization;
    }

    /**
     * 一次只读问答（A1/A6 共用，taskType 区分）。
     *
     * @param question    问句
     * @param taskType    config-qa / impact-explain
     * @param actorId     管理员 ID（限流/成本归属）
     * @param role        逻辑角色码
     * @param globalAdmin 是否平台超管
     * @param enterprise  是否企业形态
     */
    public Mono<Answer> answer(final String question, final String taskType, final String actorId,
                               final String role, final boolean globalAdmin, final boolean enterprise) {
        final long start = System.currentTimeMillis();
        final RetrievalResult retrieval = retriever.retrieve(question, role, globalAdmin, enterprise);

        // 命中但被角色/作用域/形态过滤 ≠ 未覆盖：走不同兜底文案
        if (!retrieval.visibleHits().isEmpty()) {
            return buildPrompt(question, taskType, retrieval)
                    .flatMap(prompt -> sanitization.sanitizeForStorage(prompt, "assistant-prompt"))
                    .flatMap(prompt -> llm.complete(messages(prompt), maxTokens(taskType), actorId)
                            .map(c -> verifyAndWrap(c.text(), c.totalTokens(), retrieval, actorId, taskType, start))
                            .onErrorResume(e -> Mono.just(degrade(e, actorId, taskType, start))))
                    .onErrorResume(e -> Mono.just(degrade(e, actorId, taskType, start)));
        }
        if (!retrieval.filteredIds().isEmpty()) {
            final String msg = retrieval.filteredMessages().isEmpty()
                    ? "该功能点你当前角色无权查看；如需办理请联系对应管理员或平台运维。"
                    : String.join(" ", retrieval.filteredMessages());
            return Mono.just(audited(Answer.denied(msg), actorId, taskType,
                    AssistantAuditService.OUTCOME_NO_HIT, start));
        }
        return Mono.just(audited(Answer.noHit(FALLBACK_NO_HIT), actorId, taskType,
                AssistantAuditService.OUTCOME_NO_HIT, start));
    }

    /**
     * 流式问答（体验优先：逐 chunk 输出，chunk 级 guardrail 不缓冲回放）。
     *
     * <p>流末追加一条 {@code meta} 事件携带出处与校验结论——前端据此渲染出处 chip，
     * 不必为拿引用再发一次问答（避免重复 LLM 调用）。文本 chunk 仍逐字下发不打折。</p>
     */
    public Flux<StreamEvent> stream(final String question, final String taskType, final String actorId,
                                    final String role, final boolean globalAdmin, final boolean enterprise) {
        final long start = System.currentTimeMillis();
        final RetrievalResult retrieval = retriever.retrieve(question, role, globalAdmin, enterprise);
        if (retrieval.visibleHits().isEmpty()) {
            final String msg = retrieval.filteredIds().isEmpty() ? FALLBACK_NO_HIT
                    : (retrieval.filteredMessages().isEmpty() ? "你当前角色无权查看该功能点。"
                       : String.join(" ", retrieval.filteredMessages()));
            audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, null, 0,
                    System.currentTimeMillis() - start, false, AssistantAuditService.OUTCOME_NO_HIT,
                    List.of(), List.of(), question).subscribe();
            return Flux.just(StreamEvent.chunk(msg), StreamEvent.meta(List.of(), List.of(), false));
        }

        final Sinks.Many<StreamEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        final StringBuilder full = new StringBuilder();
        // 单个状态机贯穿整条流：半截候选才能跨 chunk 拼齐再判
        final AssistantGuardrail.StreamGuard streamGuard = guardrail.newStreamGuard(retrieval);

        buildPrompt(question, taskType, retrieval)
                .flatMap(p -> sanitization.sanitizeForStorage(p, "assistant-prompt"))
                .flatMapMany(p -> llm.stream(messages(p), maxTokens(taskType), actorId))
                .subscribe(chunk -> {
                    full.append(chunk);
                    // chunk 级增量校验：未命中引用的片段被拦截，合法片段逐字下发
                    final String emitted = streamGuard.check(chunk);
                    if (!emitted.isEmpty()) {
                        sink.tryEmitNext(StreamEvent.chunk(emitted));
                    }
                }, e -> {
                    sink.tryEmitNext(StreamEvent.chunk(FALLBACK_LLM));
                    audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, null, 0,
                            System.currentTimeMillis() - start, false,
                            AssistantAuditService.OUTCOME_LLM_TIMEOUT, List.of(), citedIds(retrieval), question)
                            .subscribe();
                    sink.tryEmitNext(StreamEvent.meta(List.of(), citedIds(retrieval), false));
                    sink.tryEmitComplete();
                }, () -> {
                    // 流末冲刷：最后 chunk 若是引用候选曾被缓存等拼齐，流已结束需终局判定补发，
                    // 否则合法引用（如回答以 SC-first-steps 结尾）会被吞字
                    final String tail = streamGuard.flush();
                    if (!tail.isEmpty()) {
                        sink.tryEmitNext(StreamEvent.chunk(tail));
                    }
                    if (full.length() == 0) {
                        // LLM 全程零正文：必须兜底一条 chunk。否则流只含 meta+done，
                        // 前端空文本消息会永远停在「正在检索并生成…」（2026-12-19 现场缺陷）。
                        sink.tryEmitNext(StreamEvent.chunk(FALLBACK_EMPTY_STREAM));
                    }
                    final boolean hit = streamGuard.finish(full.toString());
                    // 流式无 usage 回执，按输出字符数粗估 tokens（成本页口径为估算）
                    audit.record(actorId, AssistantAuditService.ACTION_QA, taskType,
                            llm.resolveModel(), AssistantLlmClient.estimateTokens(full.toString()),
                            System.currentTimeMillis() - start, hit,
                            AssistantAuditService.OUTCOME_SUCCESS, citedKeys(retrieval),
                            citedIds(retrieval), question).subscribe();
                    if (hit) {
                        sink.tryEmitNext(StreamEvent.chunk("\n\n（部分内容未通过校验，请核对出处。）"));
                    }
                    sink.tryEmitNext(StreamEvent.meta(citedKeys(retrieval), citedIds(retrieval), hit));
                    sink.tryEmitComplete();
                });
        return sink.asFlux();
    }

    // ===== 内部 =====

    private Mono<String> buildPrompt(final String question, final String taskType,
                                     final RetrievalResult retrieval) {
        return Mono.fromSupplier(() -> {
            final StringBuilder sb = new StringBuilder();
            sb.append("你是 Trunkline 管理助手。只根据下面知识回答，回答必须简短、先给人话结论。\n");
            sb.append("引用配置键用反引号裸键名，引用知识单元用 FU-/SC- ID。不确定就说不确定，禁止编造键名或路径。\n");
            if (!retrieval.glossaryTerms().isEmpty()) {
                sb.append("术语对照（首次出现按此解释）：").append(String.join("；", retrieval.glossaryTerms())).append("\n");
            }
            int unitCount = 0;
            for (final KnowledgeHit h : retrieval.visibleHits()) {
                if (unitCount++ >= MAX_PROMPT_UNITS) {
                    break;
                }
                sb.append("\n--- ").append(h.id()).append(" ").append(h.title()).append(" ---\n");
                if (h.pathOnly()) {
                    sb.append("菜单路径：").append(h.menuPath()).append("（仅路径解释，不提供配置值与步骤）\n");
                } else {
                    sb.append(h.body());
                }
            }
            // 白名单运行时事实：仅 A/B/C 键名 + 当前值（bool/int 与非敏感 string）
            sb.append("\n--- 当前配置（节降域白名单键）---\n");
            for (final SavingsConfigKeys.ConfigKey k : SavingsConfigKeys.ALL) {
                sb.append(k.fullKey()).append("=").append(savings.get(k.fullKey())).append("\n");
            }
            for (final AssistantConfigKeys.ConfigKey k : AssistantConfigKeys.ALL) {
                sb.append(k.fullKey()).append("=").append(config.get(k)).append("\n");
            }
            sb.append("\n问题（").append(taskType).append("）：").append(question).append("\n");
            return sb.toString();
        });
    }

    private static List<Map<String, String>> messages(final String prompt) {
        return List.of(Map.of("role", "user", "content", prompt));
    }

    private int maxTokens(final String taskType) {
        return "generate".equals(taskType)
                ? config.getInt(AssistantConfigKeys.MAX_OUTPUT_TOKENS)
                : config.getInt(AssistantConfigKeys.QA_MAX_OUTPUT_TOKENS);
    }

    private Answer verifyAndWrap(final String text, final int tokens, final RetrievalResult retrieval,
                                  final String actorId, final String taskType, final long start) {
        final List<String> bad = guardrail.findHallucinatedRefs(text, retrieval);
        final boolean hit = !bad.isEmpty();
        final String result = hit
                ? text + "\n\n（部分内容未通过校验，请核对出处。）"
                : (text.isBlank() ? FALLBACK_NO_HIT : text);
        return audited(new Answer(result, hit, citedKeys(retrieval), citedIds(retrieval)),
                actorId, taskType, AssistantAuditService.OUTCOME_SUCCESS, start, hit, tokens);
    }

    private Answer degrade(final Throwable e, final String actorId, final String taskType, final long start) {
        // LLM 不可用/超时/凭证缺失统一归 LLM_TIMEOUT（方案的 outcome 枚举无独立 ERROR 档）
        log.warn("AI 助手降级为兜底文案: {}", e.toString());
        return audited(Answer.noHit(FALLBACK_LLM), actorId, taskType,
                AssistantAuditService.OUTCOME_LLM_TIMEOUT, start);
    }

    private Answer audited(final Answer answer, final String actorId, final String taskType,
                           final String outcome, final long start) {
        return audited(answer, actorId, taskType, outcome, start, answer.guardrailHit(), 0);
    }

    private Answer audited(final Answer answer, final String actorId, final String taskType,
                           final String outcome, final long start, final boolean guardrailHit,
                           final int tokens) {
        audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, llm.resolveModel(), tokens,
                System.currentTimeMillis() - start, guardrailHit, outcome,
                answer.citedKeys(), answer.citedEntryIds(), answer.text()).subscribe();
        return answer;
    }

    private static List<String> citedKeys(final RetrievalResult r) {
        return r.allowedRefs().stream().filter(id -> !id.startsWith("FU-") && !id.startsWith("SC-")).toList();
    }

    private static List<String> citedIds(final RetrievalResult r) {
        return r.allowedRefs().stream().filter(id -> id.startsWith("FU-") || id.startsWith("SC-")).toList();
    }

    /** 流式帧：type=chunk 为逐字文本，type=meta 为流末出处/校验结论（仅一帧）。 */
    public record StreamEvent(String type, String text, List<String> citedKeys,
                              List<String> citedEntryIds, boolean guardrailHit) {
        static StreamEvent chunk(final String text) {
            return new StreamEvent("chunk", text, List.of(), List.of(), false);
        }

        static StreamEvent meta(final List<String> keys, final List<String> ids, final boolean hit) {
            return new StreamEvent("meta", "", keys, ids, hit);
        }
    }

    /** 问答结果 DTO。 */
    public record Answer(String text, boolean guardrailHit,
                         List<String> citedKeys, List<String> citedEntryIds) {
        static Answer noHit(final String text) {
            return new Answer(text, false, List.of(), List.of());
        }

        static Answer denied(final String text) {
            return noHit(text);
        }
    }
}
