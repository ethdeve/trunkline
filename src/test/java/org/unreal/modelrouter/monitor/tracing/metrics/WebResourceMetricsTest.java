package org.unreal.modelrouter.monitor.tracing.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P9-5：静态资源只记指标，异常链路按客户端+路径限流。
 *
 * @author Trunkline Team
 */
@DisplayName("WebResourceMetrics 静态资源指标")
class WebResourceMetricsTest {

    @Test
    @DisplayName("2xx 只加计数，不建链路")
    void successShouldOnlyCount() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        WebResourceMetrics metrics = new WebResourceMetrics(registry);

        boolean buildTrace = metrics.record(exchange("/admin/assets/index.js", HttpStatus.OK));

        assertFalse(buildTrace);
        assertEquals(1.0, registry.get("trunkline_web_requests_total")
            .tag("status_class", "2xx").counter().count());
        assertEquals(0.0, registry.find("trunkline_web_errors_total").counter() == null
            ? 0.0 : registry.find("trunkline_web_errors_total").counter().count());
    }

    @Test
    @DisplayName("同一客户端同一路径 4xx 一分钟内只建一条链路")
    void repeatedClientErrorShouldBuildOneTrace() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        WebResourceMetrics metrics = new WebResourceMetrics(registry);

        assertTrue(metrics.record(exchange("/admin/assets/missing.js", HttpStatus.NOT_FOUND)));
        assertFalse(metrics.record(exchange("/admin/assets/missing-a1b2.js", HttpStatus.NOT_FOUND)));

        assertEquals(2.0, registry.get("trunkline_web_errors_total").counter().count());
        assertEquals(2.0, registry.get("trunkline_web_requests_total")
            .tag("status_class", "4xx").counter().count());
        assertNotNullClientHash(registry);
    }

    private static void assertNotNullClientHash(SimpleMeterRegistry registry) {
        assertTrue(registry.find("trunkline_web_errors_by_client_total").counter() != null);
    }

    private static MockServerWebExchange exchange(String path, HttpStatus status) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get(path)
                .remoteAddress(new InetSocketAddress("10.0.0.8", 12345))
                .build());
        exchange.getResponse().setStatusCode(status);
        return exchange;
    }
}
