package org.unreal.modelrouter.savings;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * T1.4 S2 Prompt 前缀稳定器单测。
 *
 * <p>验收①④：system 前缀字节一致（恒原对象不改写）；动态值检测记审计不拦截。</p>
 *
 * @author Trunkline Team
 */
class PromptPrefixStabilizerTest {

    private SavingsProperties properties;
    private SecurityAuditService audit;
    private PromptPrefixStabilizer stabilizer;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new SavingsProperties();
        audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(Mono.empty());
        stabilizer = new PromptPrefixStabilizer(properties, provider(audit));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T value) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private ChatDTO.Request chatWithSystem(final String systemContent) {
        return new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("system", systemContent, null),
                        new ChatDTO.Message("user", "hi", null)),
                false, null, 0.7, null, null, null, null, null, "u1", null);
    }

    @Test
    @DisplayName("验收④：开关关闭时恒原对象且零动作")
    void disabledShouldReturnSameInstanceWithNoAction() {
        final ChatDTO.Request chat = chatWithSystem("You are helpful. Now=2026-12-11T17:08:32");

        assertSame(chat, stabilizer.stabilize(chat), "恒返回原对象（验收④）");
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("开关开启 + 稳定前缀：不记审计")
    void stablePrefixShouldNotAudit() {
        properties.setPromptCacheEnabled(true);

        stabilizer.stabilize(chatWithSystem("You are a helpful assistant."));

        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("ISO 时间戳动态值：记 PROMPT_PREFIX_DYNAMICS 审计且不改写")
    void isoTimestampShouldAuditWithoutRewriting() {
        properties.setPromptCacheEnabled(true);
        final ChatDTO.Request chat =
                chatWithSystem("Current time: 2026-12-11T17:08:32, answer accordingly");

        final ChatDTO.Request result = stabilizer.stabilize(chat);

        assertSame(chat, result, "检测型不改写：恒原对象（验收①④）");
        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertEquals(PromptPrefixStabilizer.ACTION_PROMPT_PREFIX_DYNAMICS,
                captor.getValue().getAction());
        assertTrue(captor.getValue().getDetails().contains("iso-timestamp"),
                "details 应标注命中模式");
    }

    @Test
    @DisplayName("UUID 随机 ID 动态值：命中 uuid-random-id 模式")
    void uuidRandomIdShouldHitPattern() {
        properties.setPromptCacheEnabled(true);

        stabilizer.stabilize(chatWithSystem(
                "Session 550e8400-e29b-41d4-a716-446655440000 is active"));

        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertTrue(captor.getValue().getDetails().contains("uuid-random-id"));
    }

    @Test
    @DisplayName("user 消息里的动态值不算（只扫 system 段）")
    void dynamicValuesInUserMessagesAreIgnored() {
        properties.setPromptCacheEnabled(true);
        final ChatDTO.Request chat = new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("user", "run task at 2026-12-11T17:08:32", null)),
                false, null, 0.7, null, null, null, null, null, "u1", null);

        stabilizer.stabilize(chat);

        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("Anthropic wireMessages 的 system 段同样扫描")
    void wireMessagesSystemSegmentIsScanned() {
        properties.setPromptCacheEnabled(true);
        final ChatDTO.Request chat = new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("system", "stable prefix", null)),
                false, null, 0.7, null, null, null, null, null, "u1",
                ChatDTO.Options.builder().wireMessages(List.of(
                        Map.of("role", "system", "content", "Now is 2026-12-11 17:08"))).build());

        stabilizer.stabilize(chat);

        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertTrue(captor.getValue().getDetails().contains("iso-timestamp"));
    }

    @Test
    @DisplayName("厂商 cache_control 标记可识别（透传保留）")
    void vendorCacheControlIsDetectable() {
        final ChatDTO.Request withMarker = new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("system", "stable prefix", null)),
                false, null, 0.7, null, null, null, null, null, "u1",
                ChatDTO.Options.builder().wireMessages(List.of(Map.of(
                        "role", "system", "content", "stable",
                        "cache_control", Map.of("type", "ephemeral")))).build());

        assertTrue(stabilizer.hasVendorCacheControl(withMarker), "cache_control 应被识别");
        assertFalse(stabilizer.hasVendorCacheControl(chatWithSystem("plain")));
    }

    @Test
    @DisplayName("审计服务缺失时静默跳过，不改写请求")
    void missingAuditServiceFailsOpen() {
        properties.setPromptCacheEnabled(true);
        final PromptPrefixStabilizer noAudit =
                new PromptPrefixStabilizer(properties, provider(null));
        final ChatDTO.Request chat = chatWithSystem("Now=2026-12-11T17:08:32");

        assertSame(chat, noAudit.stabilize(chat));
    }
}
