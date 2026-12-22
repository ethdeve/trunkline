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
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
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
        return answer(question, taskType, actorId, role, globalAdmin, enterprise, List.of());
    }

    public Mono<Answer> answer(final String question, final String taskType, final String actorId,
                               final String role, final boolean globalAdmin, final boolean enterprise,
                               final List<ConversationTurn> context) {
        return answer(question, taskType, actorId, role, globalAdmin, enterprise, context, "zh");
    }

    /**
     * 带多轮上下文的只读问答（P1 §4.5）。上下文只含问题文本 + 单元 ID，无答案正文。
     */
    public Mono<Answer> answer(final String question, final String taskType, final String actorId,
                               final String role, final boolean globalAdmin, final boolean enterprise,
                               final List<ConversationTurn> context, final String language) {
        final long start = System.currentTimeMillis();
        return resolveRetrieval(question, role, globalAdmin, enterprise, actorId, context)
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
                        return buildPrompt(question, taskType, retrieval, role, globalAdmin,
                                enterprise, language)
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
        return stream(question, taskType, actorId, role, globalAdmin, enterprise, List.of());
    }

    /** 带多轮上下文的流式问答（方案 §4.5；context 只含意图 + 单元 ID，绝不传答案正文）。 */
    public Flux<StreamEvent> stream(final String question, final String taskType, final String actorId,
                                    final String role, final boolean globalAdmin, final boolean enterprise,
                                    final List<ConversationTurn> context) {
        return stream(question, taskType, actorId, role, globalAdmin, enterprise, context, "zh");
    }

    /** P2 多语言：language=zh/en，仅约束回答语言，不改变检索与权限口径。 */
    public Flux<StreamEvent> stream(final String question, final String taskType, final String actorId,
                                    final String role, final boolean globalAdmin, final boolean enterprise,
                                    final List<ConversationTurn> context, final String language) {
        final long start = System.currentTimeMillis();
        return resolveRetrieval(question, role, globalAdmin, enterprise, actorId, context)
                .flatMapMany(r -> doStream(question, taskType, actorId, role, globalAdmin, enterprise,
                        r, start, language));
    }

    /** 拿到（字面或意图路由）检索结果后的实际流式生成，原 stream 主体原样保留于此。 */
    private Flux<StreamEvent> doStream(final String question, final String taskType, final String actorId,
                                       final String role, final boolean globalAdmin, final boolean enterprise,
                                       final RetrievalResult retrieval, final long start,
                                       final String language) {
        // 越界主格（检索层已剪掉旁支可见命中）须明确告知口径；旁支越界不影响正常回答
        if (retrieval.visibleHits().isEmpty() && !retrieval.filteredIds().isEmpty()) {
            final String msg = retrieval.filteredMessages().isEmpty()
                    ? "你当前角色无权查看该功能点。"
                    : String.join(" ", retrieval.filteredMessages().stream().distinct().toList());
            audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, null, 0,
                    System.currentTimeMillis() - start, false, AssistantAuditService.OUTCOME_NO_HIT,
                    List.of(), List.of(), question).subscribe();
            // 越界路径故意不带候选，避免推荐用户无权访问的功能；
            // 但回传越界单元 ID 供下轮重新过滤（只传 ID，不传正文/标题）
            return Flux.just(StreamEvent.chunk(msg),
                    StreamEvent.meta(List.of(), List.of(), false, List.of(), List.of(), List.of(),
                            List.of(), contextIds(retrieval)));
        }
        if (retrieval.visibleHits().isEmpty()) {
            final String msg = noHitText(question, role, globalAdmin, enterprise);
            audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, null, 0,
                    System.currentTimeMillis() - start, false, AssistantAuditService.OUTCOME_NO_HIT,
                    List.of(), List.of(), question).subscribe();
            return Flux.just(StreamEvent.chunk(msg),
                    StreamEvent.meta(List.of(), List.of(), false, List.of(), List.of(), List.of(),
                            suggestionsOf(question, role, globalAdmin, enterprise),
                            contextIds(retrieval)));
        }

        final Sinks.Many<StreamEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        final AtomicReference<Disposable> llmSub = new AtomicReference<>();
        final long[] firstTokenAt = {-1L};
        final StringBuilder full = new StringBuilder();
        // 单个状态机贯穿整条流：半截候选才能跨 chunk 拼齐再判
        final AssistantGuardrail.StreamGuard streamGuard = guardrail.newStreamGuard(retrieval);

        llmSub.set(buildPrompt(question, taskType, retrieval, role, globalAdmin,
                enterprise, language)
                .flatMap(p -> sanitization.sanitizeForStorage(p, "assistant-prompt"))
                .flatMapMany(p -> llm.stream(messages(p), maxTokens(taskType), actorId))
                .subscribe(chunk -> {
                    full.append(chunk);
                    // chunk 级增量校验：未命中引用的片段被拦截，合法片段逐字下发
                    final String emitted = streamGuard.check(chunk);
                    if (!emitted.isEmpty()) {
                        if (firstTokenAt[0] < 0) {
                            firstTokenAt[0] = System.currentTimeMillis() - start;
                        }
                        sink.tryEmitNext(StreamEvent.chunk(emitted));
                    }
                }, e -> {
                    sink.tryEmitNext(StreamEvent.chunk(FALLBACK_LLM));
                    audit.record(actorId, AssistantAuditService.ACTION_QA, taskType, null, 0,
                            System.currentTimeMillis() - start, false,
                            AssistantAuditService.OUTCOME_LLM_TIMEOUT, List.of(), citedIds(retrieval), question)
                            .subscribe();
                    sink.tryEmitNext(citedMeta(retrieval, false));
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
                            citedIds(retrieval), question,
                            firstTokenAt[0] < 0 ? null : firstTokenAt[0]).subscribe();
                    if (hit) {
                        sink.tryEmitNext(StreamEvent.chunk("\n\n（部分内容未通过校验，请核对出处。）"));
                    }
                    sink.tryEmitNext(citedMeta(retrieval, hit));
                    sink.tryEmitComplete();
                }));
        // 下游（浏览器 abort）真取消时 dispose 上游 LLM 订阅，立即断连、不再生成与计费；
        // 取消不记 CANCELLED 审计（2026-12-22 决策①）。
        return sink.asFlux().doOnCancel(() -> {
            final Disposable d = llmSub.get();
            if (d != null && !d.isDisposed()) {
                d.dispose();
            }
        });
    }

    // ===== 内部 =====

    /**
     * P1 检索决策：字面命中直接返回（零额外延迟）；仅当真未命中且 LLM 就绪，
     * 才让 LLM 从「当前角色可见的功能清单」里选 1-3 个单元 ID，再走同一套过滤链组装。
     * 任何环节失败都回落到字面结果，绝不阻塞问答。
     */
    private Mono<RetrievalResult> resolveRetrieval(final String question, final String role,
            final boolean globalAdmin, final boolean enterprise, final String actorId) {
        return resolveRetrieval(question, role, globalAdmin, enterprise, actorId, List.of());
    }

    /**
     * P1 多轮检索决策：字面命中优先（零额外延迟）→ 历史单元 ID 重新过滤 →
     * LLM 意图路由（带最近意图）→ 字面兜底。
     *
     * <p><b>越权防线</b>：历史 ID 只是一个候选种子，必须重新过
     * {@code retrieveByIds(ids, role, globalAdmin, enterprise)}——角色/形态在每一轮重新判定，
     * OSS 用户即使上一轮命中企业版单元，这一轮也只会得到「企业版专属」口径，拿不到正文。</p>
     */
    private Mono<RetrievalResult> resolveRetrieval(final String question, final String role,
            final boolean globalAdmin, final boolean enterprise, final String actorId,
            final List<ConversationTurn> context) {
        final RetrievalResult literal = retriever.retrieve(question, role, globalAdmin, enterprise);
        // 短路：已命中（含越界命中）不走 LLM，绝大多数问答零额外调用
        if (!literal.visibleHits().isEmpty() || !literal.filteredIds().isEmpty()) {
            return Mono.just(literal);
        }
        // 历史单元 ID：白名单校验后重新过滤，绝不把上一轮的正文带进来
        final List<String> historyIds = historyIds(context);
        if (!historyIds.isEmpty()) {
            final RetrievalResult fromHistory = retriever.retrieveByIds(historyIds, role, globalAdmin, enterprise);
            if (!fromHistory.visibleHits().isEmpty() || !fromHistory.filteredIds().isEmpty()) {
                return Mono.just(fromHistory);
            }
        }
        if (!llm.isAvailable()) {
            return Mono.just(literal);
        }
        final List<CatalogEntry> catalog = retriever.catalog(role, globalAdmin, enterprise);
        if (catalog == null || catalog.isEmpty()) {
            return Mono.just(literal);
        }
        final String routePrompt = buildRoutePrompt(question, catalog, context);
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
    private static String buildRoutePrompt(final String question, final List<CatalogEntry> catalog,
                                           final List<ConversationTurn> context) {
        final StringBuilder sb = new StringBuilder();
        sb.append("你是 Trunkline 管理助手的意图分类器。从功能清单里选出最匹配用户问题的 1-3 个 ID。\n");
        sb.append("严格只输出 JSON 数组，如 [\"FU-xxx\",\"SC-yyy\"]；不要解释、不要输出清单外的 ID；无匹配输出 []。\n");
        // P1 多轮：只注入用户历史问题（意图），绝不注入历史答案正文，
        // 否则企业版口径会被当成事实带进下一轮，绕开形态过滤。
        if (context != null && !context.isEmpty()) {
            final List<String> intents = context.stream()
                    .limit(ConversationTurn.MAX_TURNS)
                    .map(ConversationTurn::question)
                    .filter(q -> q != null && !q.isBlank())
                    .map(q -> q.length() > 120 ? q.substring(0, 120) : q)
                    .toList();
            if (!intents.isEmpty()) {
                sb.append("追问时参考此前的问题意图（仅问题，不含答案）：")
                        .append(String.join(" / ", intents)).append("\n");
            }
        }
        sb.append("功能清单（ID | 名称 | 菜单路径）：\n");
        for (final CatalogEntry e : catalog) {
            sb.append(e.id()).append(" | ").append(e.title()).append(" | ").append(e.menuPath()).append("\n");
        }
        sb.append("用户问题：").append(question).append("\n");
        return sb.toString();
    }

    /**
     * 从最近 N 轮上下文收集单元 ID：仅取白名单内登记单元，去重、上限 3。
     *
     * <p>不读上下文的问题文本以外的任何字段，更不读答案——正文若参与路由，
     * 上一轮的越权口径会被 LLM 当作既成事实复述。</p>
     */
    List<String> historyIds(final List<ConversationTurn> context) {
        if (context == null || context.isEmpty()) {
            return List.of();
        }
        final Set<String> known = retriever.unitIds();
        if (known == null || known.isEmpty()) {
            return List.of();
        }
        final LinkedHashSet<String> ids = new LinkedHashSet<>();
        // 从最近一轮往前取，保证追问优先参考最新命中
        final List<ConversationTurn> recent = context.size() <= ConversationTurn.MAX_TURNS
                ? context
                : context.subList(context.size() - ConversationTurn.MAX_TURNS, context.size());
        for (int i = recent.size() - 1; i >= 0; i--) {
            final List<String> turnIds = recent.get(i).unitIds();
            if (turnIds == null) {
                continue;
            }
            for (final String id : turnIds) {
                if (id != null && known.contains(id)) {
                    ids.add(id);
                    if (ids.size() >= ROUTE_MAX_IDS) {
                        return List.copyOf(ids);
                    }
                }
            }
        }
        return List.copyOf(ids);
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
                                     final RetrievalResult retrieval, final String role,
                                     final boolean globalAdmin, final boolean enterprise,
                                     final String language) {
        return Mono.fromSupplier(() -> {
            final StringBuilder sb = new StringBuilder();
            sb.append("你是 Trunkline 管理助手。只根据下面知识回答，回答必须简短、先给人话结论。\n");
            // P2 多语言：只约束回答语言，知识单元与配置键保留原文（裸键名不可翻译）。
            sb.append("回答语言：").append("en".equalsIgnoreCase(language) ? "英语" : "中文")
                    .append("；知识正文和配置键名保持原文，不要翻译键名。\n");
            sb.append("引用配置键用反引号裸键名，引用知识单元用 FU-/SC- ID。不确定就说不确定，禁止编造键名或路径。\n");
            // P1 回答结构化：步骤用有序列表、路径用面包屑形态，前端 Markdown 渲染即获结构化版式。
            // 只约束「表达形式」，内容仍严格来自知识正文，不诱导模型输出正文里没有的路径。
            sb.append("涉及多个操作步骤时用有序列表（1. 2. 3.）逐条写，每条先说动作再说结果；"
                    + "提到功能位置时写成「A → B → C」的面包屑路径，不要写没有出现在知识里的路径。\n");
            // 防御：正文残留的内部兜底/拒绝模板若被模型当成答案照抄，会答非所问且暴露规则。
            // 不点具体字段名，避免反向诱导模型把规则本身念出来。
            sb.append("知识正文若夹带面向特定角色的兜底文案或拒绝模板等内部规则说明，那是系统元数据，禁止照抄进回答；只回答面向用户的知识内容。\n");
            // P2 个性化口径：只调详略与措辞，不扩权限、不补知识。角色/形态仍由检索层决定可见范围，
            // 这里仅让回答更贴合提问者身份（员工给步骤、管理员给完整路径）。
            sb.append(personalization(role, globalAdmin, enterprise));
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

    /**
     * P2 个性化口径：按角色/形态调整回答详略与措辞。
     *
     * <p><b>边界</b>：只影响「怎么说」，不影响「能看到什么」——可见单元仍由检索层
     * 按角色/形态剪枝。OSS 用户不提企业版术语，避免诱导模型编造不在知识里的能力。</p>
     */
    static String personalization(final String role, final boolean globalAdmin, final boolean enterprise) {
        final StringBuilder sb = new StringBuilder("回答口吻：");
        if (globalAdmin || "admin".equals(role) || "ops".equals(role)) {
            sb.append("面向管理员，可给出完整菜单路径与配置键名，步骤可稍详细。\n");
        } else if ("auditor".equals(role)) {
            sb.append("面向审计人员，只说明现状与出处，不暗示可以修改配置。\n");
        } else {
            sb.append("面向普通员工，用白话、少术语，先说结论再给 1-3 步操作；不提企业版专属能力。\n");
        }
        if (!enterprise) {
            sb.append("当前是 OSS 社区形态，不要描述企业版/license 才能用的功能细节。\n");
        }
        return sb.toString();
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

    /** 出处三元组与 citedEntryIds 同源（visibleHits 顺序），按下标一一对应供前端渲染。 */
    private static StreamEvent citedMeta(final RetrievalResult r, final boolean hit) {
        // 展示口径=实际进 Prompt 的单元（前 MAX_PROMPT_UNITS 个）。visibleHits 尾部可能还挂着
        // 关系边扩展的邻居与低分命中——它们多数没进 Prompt（模型没见过、没引用），照单全收会让
        // 出处 chip 出现一堆无关条目（2026-12-22 实测：单次回答挂 7 个引用）。
        // guardrail 校验仍用宽口径 allowedRefs，两者分离互不影响。
        final List<KnowledgeHit> hits = r.visibleHits().stream().limit(MAX_PROMPT_UNITS).toList();
        final List<String> ids = hits.stream().map(KnowledgeHit::id).toList();
        final List<String> titles = hits.stream().map(h -> emptyIfNull(h.title())).toList();
        final List<String> summaries = hits.stream().map(h -> emptyIfNull(h.summary())).toList();
        // 「（非菜单：…）」不是可跳转菜单路径，按空串下发
        final List<String> menuPaths = hits.stream()
                .map(h -> {
                    final String p = emptyIfNull(h.menuPath());
                    return p.startsWith("（") ? "" : p;
                })
                .toList();
        return StreamEvent.meta(citedKeys(r), ids, hit, titles, summaries, menuPaths, List.of(), contextIds(r));
    }

    /** 下一轮上下文候选 ID：可见命中 + 越界命中（只传 ID，越界 ID 用于下轮复判口径）。 */
    private static List<String> contextIds(final RetrievalResult r) {
        final LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (final KnowledgeHit h : r.visibleHits()) {
            ids.add(h.id());
        }
        if (!r.filteredIds().isEmpty()) {
            ids.addAll(r.filteredIds());
        }
        return ids.stream().limit(ConversationTurn.MAX_IDS_PER_TURN).toList();
    }

    /** 未命中候选结构化：title 优先作重问句（R12），经 suggest() 的角色/形态过滤。 */
    private List<Suggestion> suggestionsOf(final String question, final String role,
                                           final boolean globalAdmin, final boolean enterprise) {
        final List<CatalogEntry> entries = retriever.suggest(question, role, globalAdmin, enterprise);
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        return entries.stream().map(e -> {
            final String title = e.title() == null || e.title().isBlank() ? e.id() : e.title();
            final String path = emptyIfNull(e.menuPath());
            return new Suggestion(title, path.startsWith("（") ? "" : path, title);
        }).toList();
    }

    private static String emptyIfNull(final String s) {
        return s == null ? "" : s;
    }

    /** 流式帧：type=chunk 为逐字文本，type=meta 为流末出处/校验结论（仅一帧）。 */
    public record StreamEvent(String type, String text, List<String> citedKeys,
                              List<String> citedEntryIds, boolean guardrailHit,
                              List<String> citedTitles, List<String> citedSummaries,
                              List<String> citedMenuPaths, List<Suggestion> suggestions,
                              /** P1 多轮回传：本轮实际参与路由/命中的单元 ID（含越界过滤的）。 */
                              List<String> contextEntryIds) {
        static StreamEvent chunk(final String text) {
            return new StreamEvent("chunk", text, List.of(), List.of(), false,
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        static StreamEvent meta(final List<String> keys, final List<String> ids, final boolean hit) {
            return meta(keys, ids, hit, List.of(), List.of(), List.of(), List.of(), List.of());
        }

        static StreamEvent meta(final List<String> keys, final List<String> ids, final boolean hit,
                                final List<String> titles, final List<String> summaries,
                                final List<String> menuPaths, final List<Suggestion> suggestions) {
            return meta(keys, ids, hit, titles, summaries, menuPaths, suggestions, List.of());
        }

        static StreamEvent meta(final List<String> keys, final List<String> ids, final boolean hit,
                                final List<String> titles, final List<String> summaries,
                                final List<String> menuPaths, final List<Suggestion> suggestions,
                                final List<String> contextEntryIds) {
            return new StreamEvent("meta", "", keys, ids, hit, titles, summaries, menuPaths,
                    suggestions, contextEntryIds);
        }
    }

    /** 未命中结构化候选项（meta.suggestions）。 */
    public record Suggestion(String title, String menuPath, String question) {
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
