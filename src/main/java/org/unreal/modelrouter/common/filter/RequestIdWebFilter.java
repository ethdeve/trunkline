package org.unreal.modelrouter.common.filter;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.unreal.modelrouter.common.util.SecurityUtils;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

/**
 * 请求 ID 统一回写过滤器（issue #724 / P9-3）。
 *
 * <p>解析请求 ID（入站缺失时生成），存入 exchange attribute 并通过 beforeCommit 统一回写
 * 响应头（{@code set} 覆盖而非 {@code add}，保证恰一值）。</p>
 *
 * <p>P9-3 起同时建立 MDC 槽位：本过滤器排在 TracingWebFilter 之前，此刻真实 traceId 尚未生成，
 * 先写请求 ID 作为兜底；TracingWebFilter 建立上下文后会用真实 traceId 覆盖。
 * 通过 {@code contextWrite + contextCapture + doFinally} 让日志在响应式线程切换后仍可关联，
 * 并在请求结束时清理 MDC，防止 ThreadLocal 泄漏。</p>
 *
 * @author Trunkline Team
 */
public class RequestIdWebFilter implements WebFilter, Ordered {

    /** 请求 ID 在 exchange attribute 中的键（读取方统一从这里取）。 */
    public static final String REQUEST_ID_ATTRIBUTE = "trunkline.request-id";

    /** 响应头名（与 TracingConstants.X_REQUEST_ID 同值，本类不依赖 tracing 包）。 */
    public static final String X_REQUEST_ID_HEADER = "X-Request-ID";

    /** MDC 中的链路 ID 键，与 logback-spring.xml 的 {@code %X{traceId:-}} 对齐。 */
    public static final String MDC_TRACE_ID_KEY = "traceId";

    @Override
    public int getOrder() {
        return FilterOrderContract.REQUEST_ID;
    }

    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
        final ServerHttpRequest request = exchange.getRequest();

        final String requestId;
        final String inbound = request.getHeaders().getFirst(X_REQUEST_ID_HEADER);
        if (inbound != null && !inbound.isBlank()) {
            requestId = inbound;
        } else {
            requestId = SecurityUtils.generateId();
        }

        exchange.getAttributes().put(REQUEST_ID_ATTRIBUTE, requestId);

        final HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
        exchange.getResponse().beforeCommit(() -> {
            responseHeaders.set(X_REQUEST_ID_HEADER, requestId);
            return Mono.empty();
        });

        MDC.put(MDC_TRACE_ID_KEY, requestId);
        exchange.getAttributes().put(MDC_TRACE_ID_KEY, requestId);
        request.getAttributes().put(MDC_TRACE_ID_KEY, requestId);

        return chain.filter(exchange)
            .contextWrite(Context.of(MDC_TRACE_ID_KEY, requestId))
            .contextCapture()
            .doFinally(signal -> MDC.remove(MDC_TRACE_ID_KEY));
    }
}
