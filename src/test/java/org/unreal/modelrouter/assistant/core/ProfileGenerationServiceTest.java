/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.unreal.modelrouter.assistant.audit.AssistantAuditService;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;
import org.unreal.modelrouter.assistant.llm.AssistantLlmClient;
import org.unreal.modelrouter.router.capability.CapabilityProfileAdminService;
import org.unreal.modelrouter.router.capability.CompositeProfileProvider;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.router.capability.ProfileAdminView;
import org.unreal.modelrouter.router.capability.ProfileUpsertRequest;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T-A2 画像生成单测（方案 §9 验收 2）：JSON 解析/档位非法 400/unknown 保留/
 * source=ai 入库/优先级链。
 *
 * @author Trunkline Team
 */
class ProfileGenerationServiceTest {

    private static final String VALID_JSON = """
            {"canonicalId":"qwen3-max","modelId":"qwen3-max","vendor":"alibaba",
             "serviceType":"chat","aliases":["qwen-max"],
             "strengths":{"code":"high","chinese":"high","math":"unknown","reasoning":"mid"},
             "useCases":["客服问答"],"functionCall":"yes","contextWindow":"unknown",
             "multimodal":"unknown","streaming":true,"cost":"mid","latency":"unknown",
             "description":"测试画像"}
            """;

    private ProfileGenerationService service(CapabilityProfileAdminService admin, AssistantAuditService audit) {
        return new ProfileGenerationService(
                mock(AssistantLlmClient.class), mock(AssistantConfigService.class), audit,
                mock(ModelCapabilityProfileService.class), mock(CompositeProfileProvider.class),
                admin, new ObjectMapper());
    }

    private static Map<String, String> facts() {
        final Map<String, String> f = new LinkedHashMap<>();
        f.put("seedBaseline", "qwen3-max(alibaba)");
        f.put("existing", "无");
        f.put("useCases", "客服问答, 代码助手");
        f.put("vendors", "alibaba, openai");
        return f;
    }

    @Test
    void parseDraftMustParseJsonAndKeepUnknown() {
        final ProfileUpsertRequest draft = service(null, null).parseDraft(VALID_JSON, "qwen3-max", facts());
        assertEquals("qwen3-max", draft.getCanonicalId());
        assertEquals("alibaba", draft.getVendor());
        assertEquals("high", draft.getStrengths().getCode());
        assertEquals("unknown", draft.getStrengths().getMath(), "未知维度必须保留 unknown，禁止编造");
        assertEquals("unknown", draft.getLatency());
        assertTrue(draft.getAliases().contains("qwen-max"));
        assertTrue(draft.getReason().contains("AI 生成"));
    }

    @Test
    void parseDraftMustTolerateMarkdownFence() {
        final String fenced = "```json\n" + VALID_JSON + "\n```";
        final ProfileUpsertRequest draft = service(null, null).parseDraft(fenced, "qwen3-max", facts());
        assertEquals("qwen3-max", draft.getCanonicalId());
    }

    @Test
    void parseDraftMustFillIdentityFromModelNameWhenMissing() {
        final String noId = "{\"vendor\":\"alibaba\",\"strengths\":{},\"cost\":\"mid\"}";
        final ProfileUpsertRequest draft = service(null, null).parseDraft(noId, "qwen3-max", facts());
        assertEquals("qwen3-max", draft.getCanonicalId(), "canonicalId 缺省时回填模型名");
        assertEquals("qwen3-max", draft.getModelId());
    }

    @Test
    void illegalStrengthLevelMustBeRejected400() {
        final String illegal = VALID_JSON.replace("\"code\":\"high\"", "\"code\":\"illegal\"");
        final ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service(null, null).parseDraft(illegal, "qwen3-max", facts()));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void illegalFunctionCallFlagMustBeRejected400() {
        final String illegal = VALID_JSON.replace("\"functionCall\":\"yes\"", "\"functionCall\":\"maybe\"");
        assertThrows(ResponseStatusException.class,
                () -> service(null, null).parseDraft(illegal, "qwen3-max", facts()));
    }

    @Test
    void nonJsonOutputMustBeRejected400() {
        assertThrows(ResponseStatusException.class,
                () -> service(null, null).parseDraft("抱歉我无法生成", "qwen3-max", facts()));
    }

    @Test
    void confirmMustSaveWithSourceAi() {
        final CapabilityProfileAdminService admin = mock(CapabilityProfileAdminService.class);
        final ProfileAdminView view = new ProfileAdminView();
        view.setCanonicalId("qwen3-max");
        view.setSource(ModelCapabilityProfile.SOURCE_AI);
        when(admin.saveWithSource(any(), any(), eq(ModelCapabilityProfile.SOURCE_AI))).thenReturn(view);
        final ExtendedAuditStub auditStub = new ExtendedAuditStub();
        final AssistantAuditService audit = auditStub.audit();
        final ProfileGenerationService svc = service(admin, audit);

        final ProfileUpsertRequest draft = svc.parseDraft(VALID_JSON, "qwen3-max", facts());
        final ProfileAdminView saved = svc.confirm(draft, "admin-1");

        assertEquals(ModelCapabilityProfile.SOURCE_AI, saved.getSource());
        verify(admin).saveWithSource(any(), eq("admin-1"), eq(ModelCapabilityProfile.SOURCE_AI));
        assertTrue(auditStub.actions().contains(AssistantAuditService.ACTION_GENERATE_PROFILE),
                "确认入库须留审计");
    }

    /** 审计桩：capture action（复用真实 AssistantAuditService + mock 底层）。 */
    private static final class ExtendedAuditStub {
        private final java.util.List<String> actions = new java.util.ArrayList<>();
        private final AssistantAuditService audit;

        ExtendedAuditStub() {
            final org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService svc =
                    mock(org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService.class);
            when(svc.recordAuditEvent(any())).thenAnswer(inv -> {
                final org.unreal.modelrouter.common.dto.AuditEvent e = inv.getArgument(0);
                actions.add(e.getAction());
                return Mono.empty();
            });
            this.audit = new AssistantAuditService(svc);
        }

        AssistantAuditService audit() {
            return audit;
        }

        java.util.List<String> actions() {
            return actions;
        }
    }
}
