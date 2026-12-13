package org.unreal.modelrouter.savings.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;
import reactor.core.publisher.Mono;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * T1.2 S3b 结构化输出出站校验单测。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
class SchemaValidationFilterTest {

    @Mock
    private ObjectProvider<SavingsProperties> propertiesProvider;
    @Mock
    private ObjectProvider<SecurityAuditService> auditProvider;
    @Mock
    private SecurityAuditService auditService;

    private SavingsProperties properties;
    private SchemaValidationFilter filter;
    private ChatDTO.Request chat;

    @BeforeEach
    void setUp() {
        properties = new SavingsProperties();
        lenientMock();
        filter = new SchemaValidationFilter(new ObjectMapper(), propertiesProvider, auditProvider);
        chat = new ChatDTO.Request("gpt-x", List.of(), false, null, null, null, null,
                null, null, null, null,
                ChatDTO.Options.builder().structuredOutputs("{\"type\":\"object\"}").build());
    }

    private void lenientMock() {
        lenient().when(propertiesProvider.getIfAvailable()).thenReturn(properties);
        lenient().when(auditProvider.getIfAvailable()).thenReturn(auditService);
        lenient().when(auditService.recordEvent(any())).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("开关关闭：合法/非法 body 都通过且零审计")
    void disabledShouldPassAll() {
        properties.setOutputSchemaValidationEnabled(false);
        assertTrue(filter.validate(chat, "{invalid json"));
        verify(auditService, never()).recordEvent(any());
    }

    @Test
    @DisplayName("无 structuredOutputs 声明：不校验")
    void noStructuredOutputsShouldSkip() {
        properties.setOutputSchemaValidationEnabled(true);
        ChatDTO.Request plain = new ChatDTO.Request("gpt-x", List.of(), false, null, null, null,
                null, null, null, null, null, null);
        assertTrue(filter.validate(plain, "{invalid json"));
        verify(auditService, never()).recordEvent(any());
    }

    @Test
    @DisplayName("合法 JSON body → 通过")
    void validJsonShouldPass() {
        properties.setOutputSchemaValidationEnabled(true);
        assertTrue(filter.validate(chat, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"));
        verify(auditService, never()).recordEvent(any());
    }

    @Test
    @DisplayName("非法 JSON body → mismatch + SCHEMA_MISMATCH 审计（不拦截语义：只记审计）")
    void invalidJsonShouldAuditMismatch() {
        properties.setOutputSchemaValidationEnabled(true);
        assertFalse(filter.validate(chat, "{choices: broken"));
        verify(auditService).recordEvent(argThat(event ->
                "SCHEMA_MISMATCH".equals(event.getAction())
                        && event.getDetails() != null
                        && event.getDetails().contains("SCHEMA_MISMATCH")));
    }

    @Test
    @DisplayName("流式 / 非 JSON body（非 String/byte[]）→ 跳过校验")
    void streamingBodyShouldSkip() {
        properties.setOutputSchemaValidationEnabled(true);
        assertTrue(filter.validate(chat, new Object())); // 无法转字符串 → 跳过
        verify(auditService, never()).recordEvent(any());
    }
}
