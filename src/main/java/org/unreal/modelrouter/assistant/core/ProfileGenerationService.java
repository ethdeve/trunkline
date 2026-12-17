/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.assistant.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.unreal.modelrouter.assistant.audit.AssistantAuditService;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;
import org.unreal.modelrouter.assistant.llm.AssistantLlmClient;
import org.unreal.modelrouter.router.capability.CapabilityProfileAdminService;
import org.unreal.modelrouter.router.capability.CompositeProfileProvider;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.router.capability.ProfileAdminView;
import org.unreal.modelrouter.router.capability.ProfileUpsertRequest;
import org.unreal.modelrouter.router.capability.ProfileValidator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * T-A2 模型画像一键生成（方案 §4 T-A2 / §9 验收 2）。
 *
 * <p>链路：用户填模型名 → 收集已知事实（种子 alias 基线 / 现网画像 / 实例配置）→
 * 按 JSON Schema prompt 让 LLM 产出画像草稿（不确定写 unknown 禁止编造）→
 * Jackson 解析 + {@link ProfileValidator} 白名单校验 → 返回草稿（<b>不落库</b>）。
 * 用户确认后才走 {@link #confirm(ProfileUpsertRequest, String)} 以 source=ai 入库，
 * 复用 PUT 同一条白名单校验/乐观锁/审计/广播链路。</p>
 *
 * <p>只读生成阶段不持有写服务；确认阶段才注入写服务，与 L2 草稿范式一致。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class ProfileGenerationService {

    private static final String FALLBACK = "AI 暂不可用，画像生成失败。请手工在画像页新增，或稍后重试。";

    private final AssistantLlmClient llm;
    private final AssistantConfigService config;
    private final AssistantAuditService audit;
    private final ModelCapabilityProfileService profileService;
    private final CompositeProfileProvider composite;
    private final CapabilityProfileAdminService admin;
    private final ObjectMapper mapper;

    public ProfileGenerationService(final AssistantLlmClient llm,
                                    final AssistantConfigService config,
                                    final AssistantAuditService audit,
                                    final ModelCapabilityProfileService profileService,
                                    final CompositeProfileProvider composite,
                                    final CapabilityProfileAdminService admin,
                                    final ObjectMapper mapper) {
        this.llm = llm;
        this.config = config;
        this.audit = audit;
        this.profileService = profileService;
        this.composite = composite;
        this.admin = admin;
        this.mapper = mapper;
    }

    /** 生成画像草稿（非流式，不落库）。失败走 fail-soft：抛 400/503 由 Controller 映射文案。 */
    public Mono<ProfileUpsertRequest> generate(final String modelName, final String actorId) {
        final long start = System.currentTimeMillis();
        if (modelName == null || modelName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "模型名不能为空");
        }
        final String name = modelName.trim();
        // 事实收集走 JDBC（阻塞），切 boundedElastic，不占 event loop（方案 §3.2 响应式纪律）
        return Mono.fromCallable(() -> collectFacts(name))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(facts -> {
                    final String prompt = buildPrompt(name, facts);
                    final List<Map<String, String>> messages = List.of(Map.of("role", "user", "content", prompt));
                    return llm.complete(messages, config.getInt(AssistantConfigKeys.MAX_OUTPUT_TOKENS), actorId)
                            .map(c -> parseDraft(c.text(), name, facts))
                            .doOnSuccess(draft -> audit.record(actorId, AssistantAuditService.ACTION_GENERATE_PROFILE,
                                    "generate", llm.resolveModel(), 0,
                                    System.currentTimeMillis() - start, false,
                                    AssistantAuditService.OUTCOME_SUCCESS, List.of(), List.of(), prompt).subscribe());
                })
                .onErrorResume(e -> {
                    log.warn("A2 画像生成失败，降级: {}", e.toString());
                    audit.record(actorId, AssistantAuditService.ACTION_GENERATE_PROFILE, "generate",
                            llm.resolveModel(), 0, System.currentTimeMillis() - start, false,
                            AssistantAuditService.OUTCOME_LLM_TIMEOUT, List.of(), List.of(), name)
                            .subscribe();
                    if (e instanceof ResponseStatusException) {
                        return Mono.error(e);
                    }
                    return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, FALLBACK));
                });
    }

    /** 确认入库：复用 PUT 写链路，source 服务端裁决为 ai。 */
    public ProfileAdminView confirm(final ProfileUpsertRequest draft, final String actorId) {
        ProfileValidator.validate(draft);
        final ProfileAdminView saved = admin.saveWithSource(draft, actorId, ModelCapabilityProfile.SOURCE_AI);
        audit.record(actorId, AssistantAuditService.ACTION_GENERATE_PROFILE, "confirm",
                llm.resolveModel(), 0, 0, false, AssistantAuditService.OUTCOME_SUCCESS,
                List.of(), List.of(), saved.getCanonicalId()).subscribe();
        return saved;
    }

    // ===== 内部 =====

    /** 收集已知事实：种子 alias 基线 + 现网画像 + 实例配置名（只读，JDBC 调用放 boundedElastic）。 */
    private Map<String, String> collectFacts(final String name) {
        final Map<String, String> facts = new java.util.LinkedHashMap<>();
        final String lower = name.toLowerCase();
        final List<String> seedAliases = new ArrayList<>();
        for (ModelCapabilityProfile p : composite.builtinProfiles()) {
            if (p.matchesName(name) || (p.getVendor() != null && lower.contains(p.getVendor().toLowerCase()))) {
                seedAliases.add(p.getCanonicalId() + "(" + p.getVendor() + ")");
            }
        }
        facts.put("seedBaseline", seedAliases.isEmpty() ? "无" : String.join(", ", seedAliases));
        final Optional<ModelCapabilityProfile> existing = profileService.findByModelName(name);
        facts.put("existing", existing.map(p -> p.getCanonicalId() + " source=" + p.getSource()
                + " vendor=" + p.getVendor()).orElse("无"));
        facts.put("useCases", String.join(", ", profileService.useCases()));
        facts.put("vendors", String.join(", ", profileService.vendors()));
        return facts;
    }

    private String buildPrompt(final String name, final Map<String, String> facts) {
        final StringBuilder sb = new StringBuilder();
        sb.append("你是 Trunkline 模型画像助手。根据用户给的模型名，生成一条模型能力画像 JSON 草稿。\n");
        sb.append("严格只输出一个 JSON 对象，不要解释、不要 markdown 代码块。\n");
        sb.append("字段：canonicalId, modelId, vendor, serviceType, aliases(字符串数组), ");
        sb.append("strengths{code,chinese,math,reasoning}, useCases(字符串数组), functionCall, ");
        sb.append("contextWindow, multimodal, streaming(bool), cost, latency, description。\n");
        sb.append("档位约束：strengths 各维与 cost/latency 只能是 high/mid/low/unknown；");
        sb.append("functionCall/multimodal 只能是 yes/no/unknown；useCases 尽量取自给定词表。\n");
        sb.append("铁律：不确定一律写 unknown，禁止编造厂商承诺或未提供的数值。\n");
        sb.append("用户输入模型名：").append(name).append("\n");
        sb.append("种子别名基线：").append(facts.get("seedBaseline")).append("\n");
        sb.append("现网已有画像：").append(facts.get("existing")).append("\n");
        sb.append("合法 useCases 词表：").append(facts.get("useCases")).append("\n");
        sb.append("已知厂商：").append(facts.get("vendors")).append("\n");
        return sb.toString();
    }

    /** 解析 LLM 输出：容错 markdown 代码块，截取第一个 JSON 对象，归一 canonicalId/modelId。 */
    ProfileUpsertRequest parseDraft(final String text, final String name, final Map<String, String> facts) {
        String json = text == null ? "" : text.trim();
        if (json.startsWith("```")) {
            final int nl = json.indexOf('\n');
            if (nl > 0) {
                json = json.substring(nl + 1);
            }
            if (json.endsWith("```")) {
                json = json.substring(0, json.length() - 3);
            }
        }
        final int start = json.indexOf('{');
        final int end = json.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "AI 未返回合法画像 JSON，请重试或手工新增");
        }
        final ProfileUpsertRequest draft;
        try {
            draft = mapper.readValue(json.substring(start, end + 1), ProfileUpsertRequest.class);
        } catch (final Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "AI 画像草稿解析失败，请重试或手工新增");
        }
        if (draft.getCanonicalId() == null || draft.getCanonicalId().isBlank()) {
            draft.setCanonicalId(name);
        }
        if (draft.getModelId() == null || draft.getModelId().isBlank()) {
            draft.setModelId(name);
        }
        draft.setReason("AI 生成草稿（待人工确认）");
        // 档位非法（如 illegal）在此即被拒，与 PUT 写入同一校验器
        ProfileValidator.validate(draft);
        return draft;
    }
}
