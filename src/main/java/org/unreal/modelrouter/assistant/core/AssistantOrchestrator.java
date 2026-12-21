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
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever.CatalogEntry;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;
import org.unreal.modelrouter.auth.sanitization.SanitizationService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /** P1 意图路由：LLM 只输出 1-3 个单元 ID，200 token 足够，避免路由本身拖慢首字。 */
    private static final int ROUTE_MAX_TOKENS = 200;
    /** 意图路由最多采信 3 个单元，防止一次问句把整个知识库塞进 Prompt。 */
    private static final int ROUTE_MAX_IDS = 3;
    /** 受限输出：只认 FU-/SC- 形态的单元 ID，解析后还要过检索器 unitIds 白名单校验。 */
    private static final Pattern UNIT_ID = Pattern.compile("\\b(FU-[a-zA-Z0-9_-]+|SC-[a-zA-Z0-9_-]+)\\b");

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
        return resolveRetrieval(question, role, globalAdmin, enterprise, actorId)
                .flatMap(retrieval -> {
                    // 越界主格（检索层已剪掉旁支可见命中）须明确告知形态/角色口径，
                    // 不能降级成通用「未覆盖」；旁支越界不影响正常回答。
                    if (retrieval.visibleHits().isEmpty() && !retrieval.filteredIds().isEmpty()) {
                        final String msg = retrieval.filteredMessages().isEmpty()
                                ? "该功能点你当前角色无权查看；如需办理请联系对应管理员或平台运维。"
                                : String.join(" ", retrieval.filteredMessages().stream().distinct().toList());
                        return Mono.just(audited(Answer.denied(msg), actorId, taskType,
                                AssistantAuditService.OUTCOME_NO_HIT, start));
                    }
                    if (!retrieval.visibleHits().isEmpty()) {
                        return buildPrompt(question, taskType, retrieval)
                                .flatMap(prompt -> sanitization.sanitizeForStorage(prompt, "assistant-prompt"))
                                .flatMap(prompt -> llm.complete(messages(prompt), maxTokens(taskType), actorId)
                                        .map(c -> verifyAndWrap(c.text(), c.totalTokens(), retrieval,
                                                actorId, taskType, start))
                                        .onErrorResume(e -> Mono.just(degrade(e, actorId, taskType, start))))
                                .onErrorResume(e -> Mono.just(degrade(e, actorId, taskType, start)));
                    }
                    return Mono.just(audited(Answer.noHit(noHitText(question, role, globalAdmin, enterprise)),
                            actorId, taskType, AssistantAuditService.OUTCOME_NO_HIT, start));
                });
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
        return resolveRetrieval(question, role, globalAdmin, enterprise, actorId)
                .flatMapMany(r -> doStream(question, taskType, actorId, role, globalAdmin, enterprise, r, start));
    }

    /** 拿到（字面或意图路由）检索结果后的实际流式生成，原 stream 主体原样保留于此。 */
    private Flux<StreamEvent> doStream(final String question, final String taskType, final String actorId,
                                       final String role, final boolean globalAdmin, final boolean enterprise,
                                       final RetrievalResult retrieval, final long start) {
        // 越界主格（检索层已剪掉旁支可见命中）须明确告知口径；旁支越界不影响正常回答
        if (retrieval.visibleHits().isEmpty() && !retrieval.filteredIds().isEmpty()) {
            final String msg = retrieval.filteredMessages().isEmpty()
                    ? "你当前角色无权查看该功能点。"
                    : String.join(" ", retrieval.filteredMessages().stream().distinct().toList());
            audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, null, 0,
                    System.currentTimeMillis() - start, false, AssistantAuditService.OUTCOME_NO_HIT,
                    List.of(), List.of(), question).subscribe();
            return Flux.just(StreamEvent.chunk(msg), StreamEvent.meta(List.of(), List.of(), false));
        }
        if (retrieval.visibleHits().isEmpty()) {
            final String msg = noHitText(question, role, globalAdmin, enterprise);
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

    /**
     * P1 检索决策：字面命中直接返回（零额外延迟）；仅当真未命中且 LLM 就绪，
     * 才让 LLM 从「当前角色可见的功能清单」里选 1-3 个单元 ID，再走同一套过滤链组装。
     * 任何环节失败都回落到字面结果，绝不阻塞问答。
     */
    private Mono<RetrievalResult> resolveRetrieval(final String question, final String role,
            final boolean globalAdmin, final boolean enterprise, final String actorId) {
        final RetrievalResult literal = retriever.retrieve(question, role, globalAdmin, enterprise);
        // 短路：已命中（含越界命中）不走 LLM，绝大多数问答零额外调用
        if (!literal.visibleHits().isEmpty() || !literal.filteredIds().isEmpty()) {
            return Mono.just(literal);
        }
        if (!llm.isAvailable()) {
            return Mono.just(literal);
        }
        final List<CatalogEntry> catalog = retriever.catalog(role, globalAdmin, enterprise);
        if (catalog == null || catalog.isEmpty()) {
            return Mono.just(literal);
        }
        final String routePrompt = buildRoutePrompt(question, catalog);
        return sanitization.sanitizeForStorage(routePrompt, "assistant-prompt")
                .flatMap(prompt -> llm.complete(messages(prompt), ROUTE_MAX_TOKENS, actorId))
                .map(c -> {
                    final List<String> ids = extractUnitIds(c.text(), retriever.unitIds());
                    if (ids.isEmpty()) {
                        return literal;
                    }
                    final RetrievalResult routed = retriever.retrieveByIds(ids, role, globalAdmin, enterprise);
                    // 路由选出的单元若全被形态/角色过滤，宁可保留越界信息走「无权查看」，
                    // 也不伪装成「未覆盖」——用户问的确是那个功能。
                    return routed.visibleHits().isEmpty() && routed.filteredIds().isEmpty() ? literal : routed;
                })
                .doOnError(e -> log.warn("LLM 意图路由失败，沿用字面兜底: {}", e.toString()))
                .onErrorReturn(literal);
    }

    /** 受限分类 Prompt：清单只含可见单元，输出只认 JSON 数组，杜绝自由发挥。 */
    private static String buildRoutePrompt(final String question, final List<CatalogEntry> catalog) {
        final StringBuilder sb = new StringBuilder();
        sb.append("你是 Trunkline 管理助手的意图分类器。从功能清单里选出最匹配用户问题的 1-3 个 ID。\n");
        sb.append("严格只输出 JSON 数组，如 [\"FU-xxx\",\"SC-yyy\"]；不要解释、不要输出清单外的 ID；无匹配输出 []。\n");
        sb.append("功能清单（ID | 名称 | 菜单路径）：\n");
        for (final CatalogEntry e : catalog) {
            sb.append(e.id()).append(" | ").append(e.title()).append(" | ").append(e.menuPath()).append("\n");
        }
        sb.append("用户问题：").append(question).append("\n");
        return sb.toString();
    }

    /** 从 LLM 输出抽单元 ID；必须命中检索器登记全集，最多采信 3 个（包级可见便于单测）。 */
    static List<String> extractUnitIds(final String text, final Set<String> known) {
        if (text == null || text.isBlank() || known == null || known.isEmpty()) {
            return List.of();
        }
        final Matcher m = UNIT_ID.matcher(text);
        final Set<String> ids = new LinkedHashSet<>();
        while (m.find() && ids.size() < ROUTE_MAX_IDS) {
            final String id = m.group(1);
            if (known.contains(id)) {
                ids.add(id);
            }
        }
        return List.copyOf(ids);
    }

    /** 兜底：不让用户「换个说法」，直接给最相关的可见功能 + 菜单入口。 */
    private String noHitText(final String question, final String role,
                             final boolean globalAdmin, final boolean enterprise) {
        final List<CatalogEntry> suggestions = retriever.suggest(question, role, globalAdmin, enterprise);
        if (suggestions == null || suggestions.isEmpty()) {
            return FALLBACK_NO_HIT;
        }
        final StringBuilder sb = new StringBuilder("知识库未覆盖该问题。你可能想找：\n");
        for (final CatalogEntry e : suggestions) {
            sb.append("- ").append(e.title()).append("（").append(e.menuPath()).append("）\n");
        }
        sb.append("若都不是，请到对应功能页查看。");
        return sb.toString();
    }

    private Mono<String> buildPrompt(final String question, final String taskType,
                                     final RetrievalResult retrieval) {
        return Mono.fromSupplier(() -> {
            final StringBuilder sb = new StringBuilder();
            sb.append("你是 Trunkline 管理助手。只根据下面知识回答，回答必须简短、先给人话结论。\n");
            sb.append("引用配置键用反引号裸键名，引用知识单元用 FU-/SC- ID。不确定就说不确定，禁止编造键名或路径。\n");
            // 防御：正文残留的内部兜底/拒绝模板若被模型当成答案照抄，会答非所问且暴露规则。
            // 不点具体字段名，避免反向诱导模型把规则本身念出来。
            sb.append("知识正文若夹带面向特定角色的兜底文案或拒绝模板等内部规则说明，那是系统元数据，禁止照抄进回答；只回答面向用户的知识内容。\n");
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
