package org.unreal.modelrouter.common.filter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import org.unreal.modelrouter.config.event.AuditLogEvent;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * P9-3：控制台写操作审计事件发布。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ConsoleAuditWebFilter 控制台写操作审计")
class ConsoleAuditWebFilterTest {

    private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private WebFilterChain chain;

    private ConsoleAuditWebFilter filter;

    @BeforeEach
    void setUp() {
        filter = new ConsoleAuditWebFilter(eventPublisher);
        org.mockito.Mockito.lenient().when(chain.filter(any())).thenReturn(Mono.empty());
        MDC.put(RequestIdWebFilter.MDC_TRACE_ID_KEY, TRACE_ID);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    @DisplayName("登记过的写操作发布审计事件，携带 traceId 且不含 body")
    void knownWriteShouldPublishAuditEventWithTraceId() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.put("/api/config/instance/chat/10").build());
        exchange.getResponse().setStatusCode(HttpStatus.OK);

        filter.filter(exchange, chain).block();

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        AuditLogEvent event = (AuditLogEvent) captor.getValue();

        assertEquals("config.instance.update", event.operation());
        assertEquals(TRACE_ID, event.data().get("traceId"));
        assertEquals("PUT", event.data().get("method"));
        assertEquals("/api/config/instance/chat/10", event.data().get("path"));
        assertEquals(200, event.data().get("status"));
        assertFalse(event.data().containsKey("body"), "请求体不得进入审计事件");
    }

    @Test
    @DisplayName("读请求不发布审计事件")
    void readRequestShouldNotPublish() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/api/config/instance/chat/10").build());

        filter.filter(exchange, chain).block();

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("order 排在 TRACING 之后")
    void orderShouldBeAfterTracing() {
        assertTrue(filter.getOrder() > FilterOrderContract.TRACING);
        assertEquals(FilterOrderContract.CONSOLE_AUDIT, filter.getOrder());
    }
}
