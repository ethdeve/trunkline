/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.assistant.audit.AssistantCostService;
import org.unreal.modelrouter.assistant.audit.AssistantAnalyticsService;
import org.unreal.modelrouter.assistant.config.AssistantConfigChangeBus;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;
import org.unreal.modelrouter.assistant.core.AssistantOrchestrator;
import org.unreal.modelrouter.assistant.core.ConversationTurn;
import org.unreal.modelrouter.assistant.core.ProfileGenerationService;
import org.unreal.modelrouter.assistant.llm.AssistantLlmClient;
import org.unreal.modelrouter.assistant.ratelimit.AssistantRateLimiter;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.JwtPrincipal;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.util.RoleScopeParser;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.router.capability.ProfileAdminView;
import org.unreal.modelrouter.router.capability.ProfileUpsertRequest;
import org.unreal.modelrouter.router.model.ModelCatalogService;
import reactor.core.scheduler.Schedulers;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI 助手管理端点（方案 §3.1 / §3.3.5）。
 *
 * <p><b>总闸语义</b>：{@code assistant.enabled=false} 时业务端点（qa/stream）404；
 * 元端点 status/events 仍可用（前端感知状态与重连对账），但都走管理员鉴权。
 * <b>限流</b>：只在入口按 X-Assistant-Actor（服务端从 principal 生成，防伪造）计一次，
 * 网关 loopback 侧不重复计数。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@RestController
@RequestMapping("/api/assistant")
@Tag(name = "AI 助手", description = "只读问答/解释、状态元端点与 SSE 同步")
public final class AssistantController {

    private final AssistantConfigService config;
    private final AssistantOrchestrator orchestrator;
    private final ProfileGenerationService profileGeneration;
    private final AssistantLlmClient llm;
    private final AssistantRateLimiter rateLimiter;
    private final ObjectMapper objectMapper;
    private final AssistantConfigChangeBus changeBus;
    private final SecurityAuditService auditService;
    private final AssistantCostService costService;
    private final AssistantAnalyticsService analytics;
    private final ModelCatalogService modelCatalog;

    /** 审计复用既有可落库类型（无独立 assistant 配置事件类型，避免触碰 V1 基线哈希链）。 */
    private static final String AUDIT_EVENT_TYPE = "MONITORING_CONFIG_CHANGED";
    private static final String AUDIT_ACTION = "assistant.config.changed";

    public AssistantController(final AssistantConfigService config,
                               final AssistantOrchestrator orchestrator,
                               final ProfileGenerationService profileGeneration,
                               final AssistantLlmClient llm,
                               final AssistantRateLimiter rateLimiter,
                               final ObjectMapper objectMapper,
                               final AssistantConfigChangeBus changeBus,
                               final AssistantCostService costService,
                               final org.springframework.beans.factory.ObjectProvider<SecurityAuditService>
                                       auditProvider,
                               final ModelCatalogService modelCatalog,
                               final AssistantAnalyticsService analytics) {
        this.config = config;
        this.orchestrator = orchestrator;
        this.profileGeneration = profileGeneration;
        this.llm = llm;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
        this.changeBus = changeBus;
        this.costService = costService;
        this.auditService = auditProvider.getIfAvailable();
        this.modelCatalog = modelCatalog;
        this.analytics = analytics;
    }

    /** A1/A6 只读问答（非流式）。 */
    @PostMapping("/qa")
    @Operation(summary = "AI 只读问答/影响解释")
    public Mono<ResponseEntity<RouterResponse<AssistantOrchestrator.Answer>>> qa(
            @RequestBody final QaRequest request, final Authentication authentication) {
        if (!config.isEnabled()) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        final Actor actor = actor(authentication);
        if (!rateLimiter.tryAcquire(actor.id())) {
            return Mono.just(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(RouterResponse.error("操作过于频繁，请 " + rateLimiter.limit() + " 次/分钟的窗口过后重试")));
        }
        final String language = request.language() == null || request.language().isBlank()
                ? "zh" : request.language();
        return orchestrator.answer(request.question(), request.taskType(), actor.id(),
                        actor.role(), actor.globalAdmin(), actor.enterprise(), request.context(),
                        language)
                .map(answer -> ResponseEntity.ok(RouterResponse.success(answer)));
    }

    /** A1/A6 流式问答（原生 SSE 逐字，chunk 级 guardrail）。 */
    @PostMapping(value = "/stream", produces = "text/event-stream")
    @Operation(summary = "AI 只读问答（流式）")
    public Flux<ServerSentEvent<String>> stream(@RequestBody final QaRequest request,
                                                final Authentication authentication) {
        if (!config.isEnabled()) {
            return Flux.error(new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND));
        }
        final Actor actor = actor(authentication);
        if (!rateLimiter.tryAcquire(actor.id())) {
            return Flux.just(ServerSentEvent.<String>builder()
                    .event("error").data("操作过于频繁，请稍后重试").build());
        }
        final String language = request.language() == null || request.language().isBlank()
                ? "zh" : request.language();
        // SSE 心跳：POST + text/event-stream 在首个字节写出前服务端感知不到客户端断开
        // （无写失败信号 → doOnCancel 不触发 → 上游 LLM 照常跑完并计费，2026-12-22 实测缺陷）。
        // 每秒一行注释帧（`: keepalive`）让连接持续有写活动，客户端 abort 后下一次写立即失败，
        // cancel 才能及时传播到编排器 dispose 上游 LLM 订阅。注释行按 SSE 规范被 EventSource 忽略，
        // 不产生任何 message 事件，前端按 event 字段分帧的解析不受影响。
        final Flux<ServerSentEvent<String>> events = orchestrator.stream(request.question(), request.taskType(),
                        actor.id(), actor.role(), actor.globalAdmin(), actor.enterprise(),
                        request.context(), language)
                .map(frame -> {
                    if (!"meta".equals(frame.type())) {
                        return ServerSentEvent.<String>builder().event("chunk").data(frame.text()).build();
                    }
                    final Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("citedKeys", frame.citedKeys());
                    meta.put("citedEntryIds", frame.citedEntryIds());
                    meta.put("guardrailHit", frame.guardrailHit());
                    meta.put("citedTitles", frame.citedTitles());
                    meta.put("citedSummaries", frame.citedSummaries());
                    meta.put("citedMenuPaths", frame.citedMenuPaths());
                    meta.put("suggestions", frame.suggestions());
                    meta.put("contextEntryIds", frame.contextEntryIds());
                    try {
                        return ServerSentEvent.<String>builder()
                                .event("meta").data(objectMapper.writeValueAsString(meta)).build();
                    } catch (JsonProcessingException e) {
                        log.warn("AI 流式出处序列化失败", e);
                        return ServerSentEvent.<String>builder().event("meta").data("{}").build();
                    }
                });
        final Flux<ServerSentEvent<String>> heartbeats = Flux.interval(java.time.Duration.ofSeconds(1))
                .map(i -> ServerSentEvent.<String>builder().comment("keepalive").build());
        // 流末必发 meta（正常/降级/零命中/越界路径均如此），收到即截断心跳；done 帧在其后补发。
        return events.mergeWith(heartbeats)
                .takeUntil(e -> "meta".equals(e.event()))
                .concatWith(Mono.just(ServerSentEvent.<String>builder().event("done").data("[DONE]").build()));
    }

    /**
     * P2 使用数据分析（命中率/未命中 TOP/guardrail 率/首字 P95），从审计派生。
     * 豁免总闸 404 但仍走鉴权（配置页 OPS 可见）。
     */
    @GetMapping("/analytics")
    @Operation(summary = "AI 助手使用分析（审计派生）")
    public Mono<ResponseEntity<RouterResponse<AssistantAnalyticsService.Analytics>>> analytics(
            final Authentication authentication,
            @org.springframework.web.bind.annotation.RequestParam(name = "days", required = false, defaultValue = "30")
            final int days) {
        if (actor(authentication).role() == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return analytics.aggregate(days)
                .map(data -> ResponseEntity.ok(RouterResponse.success(data)));
    }

    /**
     * P1 截图提问：识别报错截图中的文字，回填输入框由用户确认后再走同一检索链路。
     *
     * <p>只做 OCR 文字提取，不做知识检索/回答，也不写问答审计——避免把未确认的
     * 识别结果当成用户问题落库。非多模态模型返回空串，前端提示手动输入。</p>
     */
    @PostMapping("/recognize-image")
    @Operation(summary = "识别报错截图文字（P1，仅返回识别文本）")
    public Mono<ResponseEntity<RouterResponse<Map<String, Object>>>> recognizeImage(
            @RequestBody final ImageRequest request, final Authentication authentication) {
        if (!config.isEnabled()) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        final Actor actor = actor(authentication);
        if (!rateLimiter.tryAcquire(actor.id())) {
            return Mono.just(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(RouterResponse.error("操作过于频繁，请稍后重试")));
        }
        return llm.recognizeImage(request.image(), actor.id())
                .map(text -> {
                    final Map<String, Object> data = new LinkedHashMap<>();
                    data.put("text", text == null ? "" : text.trim());
                    return ResponseEntity.ok(RouterResponse.success(data));
                });
    }

    /** T-A2 画像一键生成：产出草稿（不落库），供前端预览确认。 */
    @PostMapping("/generate-profile")
    @Operation(summary = "AI 生成画像草稿（T-A2，不落库）")
    public Mono<ResponseEntity<RouterResponse<ProfileUpsertRequest>>> generateProfile(
            @RequestBody final GenerateRequest request, final Authentication authentication) {
        if (!config.isEnabled()) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        final Actor actor = actor(authentication);
        if (!rateLimiter.tryAcquire(actor.id())) {
            return Mono.just(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(RouterResponse.error("操作过于频繁，请稍后重试")));
        }
        return profileGeneration.generate(request.modelName(), actor.id())
                .map(draft -> ResponseEntity.ok(RouterResponse.success(draft)));
    }

    /** T-A2 确认入库：source=ai，复用 PUT 写链路（乐观锁/审计/广播）。 */
    @PostMapping("/confirm-profile")
    @Operation(summary = "确认 AI 画像草稿入库（T-A2，source=ai）")
    public Mono<ResponseEntity<RouterResponse<ProfileAdminView>>> confirmProfile(
            @RequestBody final ProfileUpsertRequest draft, final Authentication authentication) {
        if (!config.isEnabled()) {
            return Mono.just(ResponseEntity.notFound().build());
        }
        final Actor actor = actor(authentication);
        if (!rateLimiter.tryAcquire(actor.id())) {
            return Mono.just(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(RouterResponse.error("操作过于频繁，请稍后重试")));
        }
        // 写链路为阻塞 JDBC，切 boundedElastic
        return Mono.fromCallable(() -> profileGeneration.confirm(draft, actor.id()))
                .subscribeOn(Schedulers.boundedElastic())
                .map(saved -> ResponseEntity.ok(RouterResponse.success(saved)));
    }

    /** 元端点：状态（豁免总闸 404，但仍走鉴权）。 */
    @GetMapping("/status")
    @Operation(summary = "助手状态（加载/重连对账用）")
    public Mono<ResponseEntity<RouterResponse<Map<String, Object>>>> status(final Authentication authentication) {
        // 鉴权由 FixedRoleAccessPolicy 的 /api/assistant/** 规则统一承担；此处只取主体
        final Actor a = actor(authentication);
        if (a.role() == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", config.isEnabled());
        data.put("llmAvailable", llm.isAvailable());
        return Mono.just(ResponseEntity.ok(RouterResponse.success(data)));
    }

    /**
     * 元端点：本月 AI 助手企业成本（配置页「企业消耗」卡片用，豁免总闸 404 但仍鉴权）。
     *
     * <p>助手系统 key 的消耗不进普通账单，本端点从助手侧审计按模型单价聚合；
     * OSS 无价表时 priced=false、cost=null，前端展示「待定价」。</p>
     */
    @GetMapping("/cost")
    @Operation(summary = "本月 AI 助手企业消耗（token / 估算金额）")
    public Mono<ResponseEntity<RouterResponse<Map<String, Object>>>> cost(final Authentication authentication) {
        if (actor(authentication).role() == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return costService.currentMonth().map(s -> {
            final Map<String, Object> data = new LinkedHashMap<>();
            data.put("totalTokens", s.totalTokens());
            data.put("taskCount", s.taskCount());
            data.put("estimatedCostCny", s.estimatedCostCny() == null ? null : s.estimatedCostCny().toPlainString());
            data.put("priced", s.priced());
            return ResponseEntity.ok(RouterResponse.success(data));
        });
    }

    /**
     * 元端点：assistant 9 键当前值（配置页 AI 助手分区回显用，豁免总闸 404 但仍鉴权）。
     *
     * <p>只读：本端点只回显 A 类热改键的当前值，不提供任何写操作；9 键在 Guardrail
     * 中均为 L3 禁区，AI 永远不能代改（方案 §7 / §6.1）。</p>
     */
    @GetMapping("/config")
    @Operation(summary = "AI 助手 9 键当前值（只读回显）")
    public Mono<ResponseEntity<RouterResponse<List<Map<String, Object>>>>> configValues(
            final Authentication authentication) {
        if (actor(authentication).role() == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        final List<Map<String, Object>> values = new ArrayList<>();
        for (final AssistantConfigKeys.ConfigKey key : AssistantConfigKeys.ALL) {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("fullKey", key.fullKey());
            row.put("value", config.get(key));
            row.put("editable", true);
            row.put("defaultValue", key.defaultValue());
            values.add(row);
        }
        return Mono.just(ResponseEntity.ok(RouterResponse.success(values)));
    }

    /**
     * 元端点：助手真正可调用的 chat 模型列表（配置页下拉数据源，豁免总闸 404 但走 OPS 鉴权）。
     *
     * <p><b>为什么不用 /api/config/type/chat/models</b>：那个端点是配置态的实例/模型名，
     * 助手 loopback 调 {@code /v1/chat/completions} 走的是<b>路由可调用分组名</b>，两者名字空间
     * 不同——照着配置态名字选，loopback 必 404 降级成一次性兜底文案（表现为「不是流式」）。
     * 这里直接复用 {@code GET /v1/models} 的同一数据源（模型分组，按 service_type=chat 过滤），
     * 保证下拉里选到的名字就是助手真正能逐字流式调通的名字。</p>
     */
    @GetMapping("/available-models")
    @Operation(summary = "助手可调用的 chat 模型（配置页下拉）")
    public Mono<ResponseEntity<RouterResponse<List<String>>>> availableModels(
            final Authentication authentication) {
        if (actor(authentication).role() == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        final List<String> chatModels = new ArrayList<>();
        for (final Map<String, Object> entry : modelCatalog.listCallableModels()) {
            if ("chat".equalsIgnoreCase(String.valueOf(entry.get("service_type")))) {
                final Object id = entry.get("id");
                if (id instanceof String name && !name.isBlank()) {
                    chatModels.add(name);
                }
            }
        }
        chatModels.sort(String::compareTo);
        return Mono.just(ResponseEntity.ok(RouterResponse.success(chatModels)));
    }

    /**
     * 元端点：热改 assistant 配置（豁免总闸 404，但仍走 OPS 鉴权）。
     *
     * <p>白名单枚举 + 值校验后写运行时覆盖，并广播到其它副本，即时生效无需重启。</p>
     */
    @PutMapping("/config")
    @Operation(summary = "热改 AI 助手配置", description = "白名单键 + 服务端值校验，即时生效")
    public Mono<ResponseEntity<RouterResponse<Map<String, Object>>>> updateConfig(
            @RequestBody final ConfigUpdateRequest request, final Authentication authentication) {
        if (actor(authentication).role() == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        if (request == null || request.key() == null || request.key().isBlank() || request.value() == null) {
            return Mono.error(ApiException.of("INVALID_REQUEST", "key 与 value 不能为空"));
        }
        final String fullKey = request.key().trim();
        final AssistantConfigKeys.ConfigKey key = AssistantConfigKeys.BY_FULL_KEY.get(fullKey);
        if (key == null) {
            return Mono.error(ApiException.of("UNKNOWN_KEY", "未知配置键: " + fullKey));
        }
        final String value = String.valueOf(request.value()).trim();
        final String validationError = validateConfigValue(key, value);
        if (validationError != null) {
            return Mono.error(ApiException.of("INVALID_VALUE", validationError));
        }

        try {
            config.set(key, value, actor(authentication).id());
        } catch (final ApiException e) {
            // DB 兜底层白名单拒绝/持久化失败：原样放行，保文案 + resolveStatus 状态码，
            // 不依赖全局兜底链路改写语义（D4/R13）。
            return Mono.error(e);
        } catch (final IllegalStateException e) {
            if ("REDIS_UNAVAILABLE".equals(e.getMessage())) {
                return Mono.error(ApiException.of("REDIS_UNAVAILABLE",
                        "多副本模式 Redis 不可用，拒绝写入", HttpStatus.SERVICE_UNAVAILABLE));
            }
            return Mono.error(ApiException.of("WRITE_FAILED", e.getMessage()));
        }
        changeBus.publish(fullKey, value);
        emitConfigAudit(fullKey);

        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", fullKey);
        result.put("value", value);
        return Mono.just(ResponseEntity.ok(RouterResponse.success(result, "配置已热更新")));
    }

    /** 服务端值校验：枚举 / URL / 非负整数。 */
    private static String validateConfigValue(final AssistantConfigKeys.ConfigKey key, final String value) {
        if (AssistantConfigKeys.ENABLED.equals(key)) {
            return isBool(value) ? null : "enabled 必须是 true/false";
        }
        if (AssistantConfigKeys.LOOPBACK_URL.equals(key)) {
            if (value.isEmpty()) {
                return null;
            }
            if (!(value.startsWith("http://") || value.startsWith("https://"))) {
                return "URL 必须以 http:// 或 https:// 开头";
            }
            return null;
        }
        if (AssistantConfigKeys.RATE_LIMIT_PER_MIN.equals(key)
                || AssistantConfigKeys.MAX_OUTPUT_TOKENS.equals(key)
                || AssistantConfigKeys.QA_MAX_OUTPUT_TOKENS.equals(key)
                || AssistantConfigKeys.TIMEOUT_SECONDS.equals(key)) {
            try {
                return Integer.parseInt(value) > 0 ? null : "数值必须 > 0";
            } catch (final NumberFormatException e) {
                return "数值格式非法: " + value;
            }
        }
        return null;
    }

    private static boolean isBool(final String value) {
        return "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value);
    }

    /** 配置变更审计（不记录 value，第三方 key 永不写日志）。 */
    private void emitConfigAudit(final String key) {
        if (auditService == null) {
            log.warn("审计服务未装配，assistant 配置变更仅记应用日志: key={}", key);
            return;
        }
        try {
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .eventType(AUDIT_EVENT_TYPE)
                    .resource("assistant-config")
                    .action(AUDIT_ACTION)
                    .details("key=" + key)
                    .success(true)
                    .build();
            auditService.recordEvent(event).subscribe(
                    v -> log.debug("assistant 配置变更审计已记录: {}", key),
                    e -> log.warn("记录 assistant 配置变更审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.warn("发送 assistant 配置变更审计异常: {}", e.toString());
        }
    }

    /** 元端点：状态翻转 SSE（跨副本广播 + 心跳携带 enabled，豁免总闸 404）。 */
    @GetMapping(value = "/events", produces = "text/event-stream")
    @Operation(summary = "助手状态翻转事件流")
    public Flux<ServerSentEvent<String>> events(final Authentication authentication) {
        if (actor(authentication).role() == null) {
            return Flux.error(new org.springframework.web.server.ResponseStatusException(HttpStatus.UNAUTHORIZED));
        }
        // 心跳帧携带 enabled 常态对账（广播 best-effort 丢失时前端 ≤10s 自愈）
        return Flux.interval(Duration.ofSeconds(5))
                .map(tick -> ServerSentEvent.<String>builder()
                        .event("heartbeat")
                        .data(String.valueOf(config.isEnabled()))
                        .build());
    }

    // ===== 内部：从已鉴权 principal 生成 actor（客户端伪造头无效）=====

    /**
     * 平台超管判定（与 FixedRoleAuthorizationManager.isPlatformAdmin 同口径，包级可见便于单测）。
     * 旧写法 {@code p.hasRole("PLATFORM_ADMIN")} 是社区版从不签发的预留角色，真超管恒被判 false，
     * 命中平台超管专属单元时误走越权兜底（现场缺陷：admin 问「多租户怎么建」被当成非超管）。
     */
    static boolean isGlobalAdmin(final JwtPrincipal p, final boolean flatAdmin) {
        if (p == null) {
            return false;
        }
        return !p.hasTenantRoles()
                ? flatAdmin
                : RoleScopeParser.fromList(p.getTenantRoles()).globalRoles().contains("ADMIN");
    }

    private Actor actor(final Authentication auth) {
        // WebFlux 下 SecurityContextHolder 静态上下文不可靠（Reactor×ThreadLocal），由端点注入 Authentication
        if (auth == null) {
            return new Actor("anonymous", "public", false, false);
        }
        final JwtPrincipal p = auth.getPrincipal() instanceof JwtPrincipal jp ? jp
                : (auth.getDetails() instanceof JwtPrincipal dp ? dp : null);
        if (p == null) {
            final String id = auth.getPrincipal() instanceof String s && !s.isBlank() ? s : "anonymous";
            return new Actor(id, "public", false, false);
        }
        final String id = p.getName();
        final boolean admin = p.isAdmin();
        final boolean ops = p.hasRole("ops") || p.hasRole("OPS")
                || p.hasRole("operator") || p.hasRole("OPERATOR");
        final boolean auditor = p.hasRole("auditor") || p.hasRole("AUDITOR");
        final String role = admin ? "admin" : (ops ? "ops" : (auditor ? "auditor" : "user"));
        return new Actor(id, role, isGlobalAdmin(p, admin), false);
    }

    private record Actor(String id, String role, boolean globalAdmin, boolean enterprise) {
    }

    /** 问答请求。context 为最近会话轮次（只含问题 + 单元 ID，不含答案正文）。 */
    public record QaRequest(String question, String taskType, List<ConversationTurn> context,
                            String language) {
        /** 兼容旧客户端：不传 context/language 等价于零上下文 + 中文回答。 */
        public QaRequest(final String question, final String taskType) {
            this(question, taskType, List.of(), "zh");
        }

        public QaRequest(final String question, final String taskType,
                         final List<ConversationTurn> context) {
            this(question, taskType, context, "zh");
        }
    }

    /** 截图识别请求：image 为带 data URI 前缀的 base64 图片。 */
    public record ImageRequest(String image) {
    }

    /** 画像生成请求（T-A2）。 */
    public record GenerateRequest(String modelName) {
    }

    /** 配置热改请求。 */
    public record ConfigUpdateRequest(String key, Object value) {
    }
}
