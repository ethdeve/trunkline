package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T1.3 G7 客户端断连审计钩子单测。
 *
 * @author Trunkline Team
 */
class ClientDisconnectAuditorTest {

    private SecurityAuditService audit;
    private ClientDisconnectAuditor auditor;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(Mono.empty());
        auditor = new ClientDisconnectAuditor(provider(audit));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T value) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private ServerHttpRequest requestWithHeaders() {
        final ServerHttpRequest request = mock(ServerHttpRequest.class);
        final HttpHeaders headers = new HttpHeaders();
        headers.add(TaskAttributionFilter.H_TASK_ID, "task-001");
        headers.add(TaskAttributionFilter.H_BUSINESS_LINE, "billing");
        headers.add(OutputBudgetPolicy.TASK_TYPE_HEADER, "summarize");
        lenient().when(request.getHeaders()).thenReturn(headers);
        return request;
    }

    @Test
    @DisplayName("断连记录 CLIENT_DISCONNECT 审计并携带任务归因标签")
    void recordsAuditWithAttributionLabels() {
        auditor.record(requestWithHeaders());

        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertEquals(ClientDisconnectAuditor.ACTION_CLIENT_DISCONNECT,
                captor.getValue().getAction());
        final String details = captor.getValue().getDetails();
        assertTrue(details.contains("task-001"), "details 应含 X-Task-Id");
        assertTrue(details.contains("summarize"), "details 应含 X-Task-Type");
        assertTrue(details.contains("billing"), "details 应含 X-Business-Line");
    }

    @Test
    @DisplayName("无任务标签头时仍正常记录（字段为 null 不参与）")
    void recordsAuditWithoutLabels() {
        final ServerHttpRequest request = mock(ServerHttpRequest.class);
        lenient().when(request.getHeaders()).thenReturn(new HttpHeaders());

        assertDoesNotThrow(() -> auditor.record(request));

        verify(audit).recordEvent(any(SecurityAuditEvent.class));
    }

    @Test
    @DisplayName("请求为 null 时安全兜底")
    void nullRequestIsSafe() {
        assertDoesNotThrow(() -> auditor.record(null));
        verify(audit).recordEvent(any(SecurityAuditEvent.class));
    }

    @Test
    @DisplayName("审计服务未装配时静默跳过")
    void missingAuditServiceSkipsSilently() {
        final ClientDisconnectAuditor noAudit =
                new ClientDisconnectAuditor(provider(null));

        assertDoesNotThrow(() -> noAudit.record(requestWithHeaders()));
    }

    @Test
    @DisplayName("审计服务抛异常时 fail-open，不向外传播")
    void auditFailureFailsOpen() {
        when(audit.recordEvent(any(SecurityAuditEvent.class)))
                .thenThrow(new IllegalStateException("audit down"));

        assertDoesNotThrow(() -> auditor.record(requestWithHeaders()));
    }

    @Test
    @DisplayName("audit provider 返回 null 时不触发审计调用")
    void noAuditProviderNoInteraction() {
        final ClientDisconnectAuditor auditorWithNullProvider =
                new ClientDisconnectAuditor(null);

        assertDoesNotThrow(() -> auditorWithNullProvider.record(requestWithHeaders()));
        verifyNoInteractions(audit);
    }
}
