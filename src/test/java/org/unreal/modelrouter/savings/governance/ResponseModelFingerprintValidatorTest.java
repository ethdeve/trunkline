package org.unreal.modelrouter.savings.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T2.1 G6: ResponseModelFingerprintValidator 测试（验收③：不一致产审计）.
 */
@DisplayName("T2.1 响应模型指纹校验测试")
class ResponseModelFingerprintValidatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SecurityAuditService audit;
    private ResponseModelFingerprintValidator validator;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class)))
                .thenReturn(reactor.core.publisher.Mono.empty());
        final ObjectProvider<SecurityAuditService> provider = mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(audit);
        validator = new ResponseModelFingerprintValidator(provider);
    }

    @Test
    @DisplayName("响应 model 与声明不一致 → 产 MODEL_FINGERPRINT_MISMATCH 审计")
    void mismatchAudits() throws Exception {
        validator.validate(MAPPER.readTree("{\"model\":\"cheap-model\"}"),
                "gpt-4o", null, "t1");
        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertTrue(captor.getValue().getDetails().contains("gpt-4o"));
        assertTrue(captor.getValue().getDetails().contains("cheap-model"));
    }

    @Test
    @DisplayName("模型一致 → 不审计")
    void consistentSkips() throws Exception {
        validator.validate(MAPPER.readTree("{\"model\":\"gpt-4o\"}"), "gpt-4o", null, "t1");
        verify(audit, never()).recordEvent(any());
    }

    @Test
    @DisplayName("日期快照后缀归一 → 不误报")
    void dateSuffixNormalized() throws Exception {
        validator.validate(MAPPER.readTree("{\"model\":\"gpt-4o-2024-11-20\"}"),
                "GPT-4O", null, "t1");
        verify(audit, never()).recordEvent(any());
    }

    @Test
    @DisplayName("网关池名改写凭据存在 → 豁免，不审计")
    void gatewayRewriteExempt() throws Exception {
        validator.validate(MAPPER.readTree("{\"model\":\"instance-001\"}"),
                "my-pool", "instance-001", "t1");
        verify(audit, never()).recordEvent(any());
    }

    @Test
    @DisplayName("响应无 model 字段 → 不审计")
    void missingModelSkips() throws Exception {
        validator.validate(MAPPER.readTree("{\"choices\":[]}"), "gpt-4o", null, "t1");
        verify(audit, never()).recordEvent(any());
    }

    @Test
    @DisplayName("流式 String 入口：inconsistent 纯判定")
    void inconsistentPureDecision() {
        assertTrue(ResponseModelFingerprintValidator.inconsistent("gpt-4o", "cheap-model"));
        assertFalse(ResponseModelFingerprintValidator.inconsistent(null, "cheap-model"));
        assertFalse(ResponseModelFingerprintValidator.inconsistent("gpt-4o", "unknown"));
    }

    @Test
    @DisplayName("流式 validateModel 入口：不一致审计（验收③流式侧）")
    void streamingModelAudits() {
        validator.validateModel("gpt-4o", "cheap-model", null, "t1");
        verify(audit).recordEvent(any(SecurityAuditEvent.class));
    }
}
