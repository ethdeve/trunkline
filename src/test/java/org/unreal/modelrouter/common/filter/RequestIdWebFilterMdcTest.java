package org.unreal.modelrouter.common.filter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * P9-3：MDC 在下游可用、请求结束后清空。
 *
 * @author Trunkline Team
 */
@DisplayName("RequestIdWebFilter MDC 贯通")
class RequestIdWebFilterMdcTest {

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    @DisplayName("MDC 写入请求 ID 兜底值，doFinally 后清空")
    void mdcShouldBeAvailableDownstreamAndCleared() {
        RequestIdWebFilter filter = new RequestIdWebFilter();
        WebFilterChain chain = mock(WebFilterChain.class);
        AtomicReference<String> seen = new AtomicReference<>();
        when(chain.filter(any())).thenAnswer(inv -> {
            seen.set(MDC.get(RequestIdWebFilter.MDC_TRACE_ID_KEY));
            return Mono.empty();
        });

        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/v1/models")
                .header(RequestIdWebFilter.X_REQUEST_ID_HEADER, "abc")
                .build());
        filter.filter(exchange, chain).block();

        assertEquals("abc", seen.get(), "下游应能看到 MDC 值");
        assertNull(MDC.get(RequestIdWebFilter.MDC_TRACE_ID_KEY), "请求结束后 MDC 必须清空");
    }
}
