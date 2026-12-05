package org.unreal.modelrouter.common.filter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.unreal.modelrouter.common.util.SecurityUtils;
import org.unreal.modelrouter.config.event.AuditLogEvent;
import org.unreal.modelrouter.monitor.tracing.helper.ConsoleOperationNames;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 控制台写操作审计过滤器（P9-3）。
 *
 * <p>过滤器 → {@code AuditLogEvent} → {@code ConfigAuditEventListener} → {@code config_audit_log}
 * 这条链路此前缺发布点。本过滤器只对 ConsoleOperationNames 登记过的写方法发布事件，
 * 并记录 method/path/status/traceId，不记录请求体（防密钥泄漏）。</p>
 *
 * <p>顺序排在 TracingWebFilter 之后（{@link FilterOrderContract#CONSOLE_AUDIT}），
 * 这样过滤器入口的 MDC 里已经是真实的 tracing traceId，而不是请求 ID 兜底值。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConsoleAuditWebFilter implements WebFilter, Ordered {

    private static final String ADMIN_API_PREFIX = "/admin/api/";
    private static final String API_PREFIX = "/api/";

    private final ApplicationEventPublisher eventPublisher;

    @Override
    public int getOrder() {
        return FilterOrderContract.CONSOLE_AUDIT;
    }

    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
        final String path = exchange.getRequest().getPath().value();
        final HttpMethod method = exchange.getRequest().getMethod();

        if (method == null || !isConsoleApi(path) || !ConsoleOperationNames.isWriteMethod(method.name())) {
            return chain.filter(exchange);
        }

        final String operation = ConsoleOperationNames.resolve(method.name(), path);
        if (operation == null) {
            return chain.filter(exchange);
        }

        final String traceId = MDC.get(RequestIdWebFilter.MDC_TRACE_ID_KEY);
        final long startedAt = System.currentTimeMillis();

        return SecurityUtils.getCurrentUserIdReactive()
            .defaultIfEmpty("unknown")
            .onErrorReturn("unknown")
            .flatMap(userId -> chain.filter(exchange)
                .doFinally(signal -> publish(
                    operation, path, method.name(), startedAt, traceId,
                    resolveOperator(userId), exchange)));
    }

    private static String resolveOperator(final String reactiveUserId) {
        return reactiveUserId != null && !reactiveUserId.isBlank() ? reactiveUserId : "unknown";
    }

    private static boolean isConsoleApi(final String path) {
        return path.startsWith(ADMIN_API_PREFIX) || path.startsWith(API_PREFIX);
    }

    private void publish(final String operation,
                         final String path,
                         final String method,
                         final long startedAt,
                         final String traceId,
                         final String userId,
                         final ServerWebExchange exchange) {
        try {
            final HttpStatusCode status = exchange.getResponse().getStatusCode();
            final Map<String, Object> data = new LinkedHashMap<>();
            data.put("method", method);
            data.put("path", path);
            data.put("status", status != null ? status.value() : 0);
            data.put("duration_ms", System.currentTimeMillis() - startedAt);
            if (traceId != null && !traceId.isBlank()) {
                data.put("traceId", traceId);
            }

            eventPublisher.publishEvent(AuditLogEvent.serviceConfig(
                operation, ConsoleOperationNames.stripQueryAndAdminPrefix(path), data, userId));
        } catch (RuntimeException e) {
            // 审计失败不能影响业务响应
            log.debug("发布控制台审计事件失败: operation={}, path={}", operation, path, e);
        }
    }
}
