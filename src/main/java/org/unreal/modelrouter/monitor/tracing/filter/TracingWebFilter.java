package org.unreal.modelrouter.monitor.tracing.filter;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.unreal.modelrouter.common.util.ClientIpResolver;
import org.unreal.modelrouter.monitor.tracing.TracingConstants;
import org.unreal.modelrouter.monitor.tracing.TracingContext;
import org.unreal.modelrouter.monitor.tracing.TracingContextHolder;
import org.unreal.modelrouter.monitor.tracing.TracingService;
import org.unreal.modelrouter.monitor.tracing.logger.StructuredLogger;
import org.unreal.modelrouter.monitor.tracing.performance.TracingPerformanceMonitor;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * 追踪Web过滤器
 * 
 * 在WebFlux过滤器链的最前端拦截HTTP请求，实现：
 * - 创建根Span并设置HTTP相关属性
 * - 提取和注入追踪上下文
 * - 记录请求开始和结束时间
 * - 处理异常情况下的Span状态设置
 * - 集成结构化日志记录
 * 
 * @author JAiRouter Team
 * @modified Trunkline Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TracingWebFilter implements WebFilter, Ordered {
    
    private final TracingService tracingService;
    private final @Lazy StructuredLogger structuredLogger;
    private final TracingPerformanceMonitor performanceMonitor;
    
    /**
     * 追踪过滤器顺序：在 CachedBody/writeableHeaders/metrics 之后、Security 链之前
     * （顺序契约见 {@link org.unreal.modelrouter.common.filter.FilterOrderContract}）。
     */
    @Override
    public int getOrder() {
        return org.unreal.modelrouter.common.filter.FilterOrderContract.TRACING;
    }
    
    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
        // 检查是否需要跳过追踪
        if (shouldSkipTracing(exchange)) {
            return chain.filter(exchange);
        }
        
        // 检查是否已存在追踪上下文（避免重复创建 traceId）
        TracingContext existingContext = exchange.getAttribute(TracingConstants.ContextKeys.TRACING_CONTEXT);
        if (existingContext != null && existingContext.isActive()) {
            log.debug("已存在追踪上下文，跳过重复创建: traceId={}", existingContext.getTraceId());
            // P9-3：复用外部 trace 时也要把 traceId 放进 MDC，供日志与审计使用
            org.slf4j.MDC.put(
                org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY,
                existingContext.getTraceId());
            return chain.filter(exchange)
                .contextWrite(Context.of(
                    TracingConstants.ContextKeys.TRACING_CONTEXT, existingContext,
                    TracingConstants.ContextKeys.TRACE_ID, existingContext.getTraceId(),
                    TracingConstants.ContextKeys.SPAN_ID, existingContext.getSpanId(),
                    org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY,
                    existingContext.getTraceId()
                ))
                .doFinally(signal -> org.slf4j.MDC.remove(
                    org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY));
        }
        
        long startTime = System.currentTimeMillis();

        // 追踪是否可用必须在"业务链之外"先决定。原实现把 chain.filter(exchange) 包在
        // flatMap 内、再对整个 Mono 挂 onErrorResume 兜底重新执行过滤器链，由此产生两个缺陷：
        //   1) 业务链自身抛错时会命中该兜底 → 整条过滤器链被第二次执行（响应/审计/指标翻倍），
        //      且原始异常被吞掉，客户端看到的是第二次执行的结果；
        //   2) 兜底无法区分"追踪初始化失败"与"业务失败"，日志语义也是错的。
        // 不能用 switchIfEmpty 兜底（Mono<Void> 恒 complete empty，会在每次成功请求上误触发）。
        return tracingService.createRootSpan(exchange)
            .onErrorResume(tracingError -> {
                log.warn("追踪初始化失败，跳过追踪继续处理请求: {}", tracingError.getMessage());
                return Mono.empty();
            })
            .map(Optional::of)
            .defaultIfEmpty(Optional.<TracingContext>empty())
            .flatMap(maybeContext -> maybeContext.isPresent()
                ? tracedChain(exchange, chain, maybeContext.get(), startTime)
                : chain.filter(exchange));
    }

    /**
     * 执行带追踪的业务链.
     *
     * <p>业务链在本方法内<b>恰好执行一次</b>：追踪前置（请求日志、上下文设置、上下文传播）
     * 失败时降级为直接放行——此时业务链尚未执行，故不存在重复执行；业务链自身的异常不做
     * 任何捕获，原样向上传播，交给全局异常处理器。</p>
     */
    private Mono<Void> tracedChain(final ServerWebExchange exchange, final WebFilterChain chain,
                                   final TracingContext context, final long startTime) {
        final Context reactorContext;
        try {
            // 记录请求开始
            structuredLogger.logRequest(exchange.getRequest(), context);

            // 设置追踪上下文到ThreadLocal（用于同步代码访问）
            TracingContextHolder.setCurrentContext(context);

            // P9-3：RequestIdWebFilter 先写了请求 ID 兜底，这里用真实 traceId 覆盖 MDC，
            // 让后续日志与审计过滤器看到的是 traceparent 的 trace-id。
            org.slf4j.MDC.put(
                org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY,
                context.getTraceId());

            // 设置追踪上下文到exchange属性中（覆盖请求 ID 兜底值）
            exchange.getAttributes().put(TracingConstants.ContextKeys.TRACING_CONTEXT, context);
            exchange.getAttributes().put(
                org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY,
                context.getTraceId());

            // 在Reactor上下文中传播追踪信息
            reactorContext = Context.of(
                TracingConstants.ContextKeys.TRACING_CONTEXT, context,
                TracingConstants.ContextKeys.TRACE_ID, context.getTraceId(),
                TracingConstants.ContextKeys.SPAN_ID, context.getSpanId(),
                org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY,
                context.getTraceId()
            );
        } catch (Exception tracingError) {
            // 追踪故障不得影响业务：此处业务链尚未执行，降级放行不会造成重复执行
            log.warn("追踪前置处理失败，跳过追踪继续执行主业务流程", tracingError);
            return chain.filter(exchange);
        }

        // 继续处理链，并在完成时记录响应（业务链异常不在此捕获，由上层处理）
        //
        // v3.5 修复：共享 TracingContext 的 currentSpan 跨线程读取存在可见性竞态，
        // 响应完成回调上 getTraceId() 可能返回空串，finishHttpSpan 的 isActive()
        // 检查会直接跳过落库——模型调用（/v1/**）的入口 span 因此从未进入查询服务：
        // 高级查询列表里搜不到模型调用，与调用历史点 Trace ID 看到的链路对不上。
        // 此处在入口线程同步捕获 traceId 与根 Span 快照，完成回调只使用快照，
        // 不再依赖跨线程可变状态（快照随 Reactor 信号传递，有 happens-before 保证）。
        final String capturedTraceId = context.getTraceId();
        final Span capturedRootSpan = context.getCurrentSpan();

        return chain.filter(exchange)
            .contextWrite(reactorContext)
            .doOnSuccess(v -> handleSuccess(exchange, context, startTime, capturedTraceId, capturedRootSpan))
            .doOnError(error -> handleError(exchange, context, error, startTime, capturedTraceId, capturedRootSpan))
            .doFinally(signal -> {
                org.slf4j.MDC.remove(
                    org.unreal.modelrouter.common.filter.RequestIdWebFilter.MDC_TRACE_ID_KEY);
                finishSpan(capturedRootSpan);
            });
    }
    
    /**
     * 检查是否应该跳过追踪
     */
    private boolean shouldSkipTracing(final ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        
        // 跳过健康检查和监控端点
        if (path.startsWith("/actuator/health")
            || path.startsWith("/actuator/metrics")
            || path.startsWith("/actuator/prometheus")) {
            return true;
        }
        
        // 跳过静态资源
        if (path.startsWith("/swagger-ui/")
            || path.startsWith("/webjars/")
            || path.startsWith("/v3/api-docs/")) {
            return true;
        }
        
        return false;
    }
    
    /**
     * 处理请求成功完成
     */
    private void handleSuccess(final ServerWebExchange exchange, final TracingContext context, final long startTime,
                               final String capturedTraceId, final Span capturedRootSpan) {
        try {
            long duration = System.currentTimeMillis() - startTime;

            // 设置响应相关的Span属性
            setResponseAttributes(context, exchange, duration);

            // 记录响应日志
            structuredLogger.logResponse(exchange.getResponse(), context, duration);

            // 记录性能指标
            recordPerformanceMetrics(exchange, context, startTime, duration, true);

            // 完成HTTP追踪并记录到查询服务（使用入口快照，不受跨线程可见性影响）
            tracingService.finishHttpSpan(exchange, context, duration, startTime, capturedTraceId, capturedRootSpan);

            // 检查是否为慢请求并触发优化
            if (duration > 5000) { // 超过5秒的请求
                String operationName = buildOperationName(exchange.getRequest());
                log.warn("检测到慢请求: {} 耗时 {}ms", operationName, duration);
                triggerSlowRequestOptimization(operationName, duration, context);
            }

            log.debug("HTTP请求处理成功，耗时: {}ms (traceId: {}, spanId: {})",
                    duration, capturedTraceId,
                    capturedRootSpan != null ? capturedRootSpan.getSpanContext().getSpanId() : "");
        } catch (Exception e) {
            log.debug("处理成功响应时发生错误", e);
        }
    }

    /**
     * 处理请求错误
     */
    private void handleError(
            final ServerWebExchange exchange, final TracingContext context,
            final Throwable error, final long startTime,
            final String capturedTraceId, final Span capturedRootSpan) {
        try {
            long duration = System.currentTimeMillis() - startTime;

            // 设置错误相关的Span属性
            setErrorAttributes(context, error);
            setResponseAttributes(context, exchange, duration);

            // 记录错误日志
            structuredLogger.logError(error, context);

            // 记录错误性能指标
            recordErrorPerformanceMetrics(exchange, context, startTime, duration, error);

            // 完成HTTP追踪并记录到查询服务（错误情况，使用入口快照）
            tracingService.finishHttpSpan(exchange, context, duration, startTime, capturedTraceId, capturedRootSpan);

            log.debug("HTTP请求处理失败，耗时: {}ms (traceId: {}, spanId: {})",
                    duration, capturedTraceId,
                    capturedRootSpan != null ? capturedRootSpan.getSpanContext().getSpanId() : "", error);
        } catch (Exception e) {
            log.debug("处理错误响应时发生错误", e);
        }
    }

    /**
     * 完成Span（使用入口捕获的根 Span 快照，避免跨线程读到被置换/失效的 currentSpan）
     */
    private void finishSpan(final Span capturedRootSpan) {
        try {
            if (capturedRootSpan != null && capturedRootSpan.isRecording()) {
                capturedRootSpan.end();
            }
        } catch (Exception e) {
            log.debug("完成Span时发生错误", e);
        }
    }
    
    /**
     * 设置响应相关属性
     */
    private void setResponseAttributes(
            final TracingContext context, final ServerWebExchange exchange,
            final long duration) {
        if (context == null || !context.isActive()) {
            return;
        }
        
        try {
            Span currentSpan = context.getCurrentSpan();
            ServerHttpResponse response = exchange.getResponse();
            
            // 响应状态码
            org.springframework.http.HttpStatusCode statusCode = response.getStatusCode();
            if (statusCode != null) {
                currentSpan.setAttribute(TracingConstants.HttpAttributes.STATUS_CODE, statusCode.value());
                
                // 根据状态码设置Span状态
                if (statusCode.is4xxClientError() || statusCode.is5xxServerError()) {
                    currentSpan.setStatus(StatusCode.ERROR, "HTTP " + statusCode.value());
                } else {
                    currentSpan.setStatus(StatusCode.OK);
                }
            }
            
            // 响应大小（安全地获取，避免修改headers）
            try {
                long contentLength = response.getHeaders().getContentLength();
                if (contentLength > 0) {
                    currentSpan.setAttribute(TracingConstants.HttpAttributes.RESPONSE_SIZE, contentLength);
                }
            } catch (Exception e) {
                log.debug("获取响应大小时发生错误", e);
            }
            
            // 响应时间
            currentSpan.setAttribute(TracingConstants.HttpAttributes.RESPONSE_TIME, duration);
            
        } catch (Exception e) {
            log.debug("设置响应属性时发生错误", e);
        }
    }
    
    /**
     * 设置错误相关属性
     */
    private void setErrorAttributes(final TracingContext context, final Throwable error) {
        if (context == null || !context.isActive() || error == null) {
            return;
        }
        
        try {
            Span currentSpan = context.getCurrentSpan();
            
            // 设置错误状态
            currentSpan.setStatus(StatusCode.ERROR, error.getMessage());
            
            // 设置错误属性
            currentSpan.setAttribute(TracingConstants.ErrorAttributes.ERROR, true);
            currentSpan.setAttribute(TracingConstants.ErrorAttributes.ERROR_TYPE, error.getClass().getSimpleName());
            currentSpan.setAttribute(TracingConstants.ErrorAttributes.ERROR_MESSAGE, error.getMessage());
            
            // 添加错误事件
            context.addEvent(TracingConstants.Events.ERROR_OCCURRED, 
                java.util.Map.of(
                    "error.type", error.getClass().getSimpleName(),
                    "error.message", error.getMessage() != null ? error.getMessage() : "",
                    "timestamp", Instant.now().toString()
                ));
            
        } catch (Exception e) {
            log.debug("设置错误属性时发生错误", e);
        }
    }
    
    /**
     * 构建操作名称
     */
    private String buildOperationName(final ServerHttpRequest request) {
        String method = request.getMethod() != null ? request.getMethod().name() : "UNKNOWN";
        String path = request.getPath().value();
        
        // 简化路径，移除查询参数
        if (path.contains("?")) {
            path = path.substring(0, path.indexOf("?"));
        }

        // P9-2：管理面写操作用可读名，采样器据此强制采样；读请求保持「方法 + 路径」。
        final String readable =
            org.unreal.modelrouter.monitor.tracing.helper.ConsoleOperationNames
                .resolve(method, path);
        if (readable != null) {
            return readable;
        }

        return method + " " + path;
    }
    
    /**
     * 记录性能指标
     */
    private void recordPerformanceMetrics(final ServerWebExchange exchange, final TracingContext context, 
                                         final long startTime, final long duration, final boolean success) {
        try {
            String operationName = buildOperationName(exchange.getRequest());
            Map<String, Object> metadata = createPerformanceMetadata(exchange, context, success);
            
            performanceMonitor.recordOperationPerformance(
                operationName,
                startTime,
                System.currentTimeMillis(),
                success,
                metadata
            ).subscribe(
                null,
                error -> log.debug("记录性能指标失败", error)
            );
        } catch (Exception e) {
            log.debug("记录性能指标异常", e);
        }
    }
    
    /**
     * 记录错误性能指标
     */
    private void recordErrorPerformanceMetrics(final ServerWebExchange exchange, final TracingContext context,
                                              final long startTime, final long duration, final Throwable error) {
        try {
            String operationName = buildOperationName(exchange.getRequest());
            Map<String, Object> metadata = createErrorMetadata(exchange, context, error);
            
            performanceMonitor.recordOperationPerformance(
                "error." + operationName,
                startTime,
                System.currentTimeMillis(),
                false,
                metadata
            ).subscribe(
                null,
                perfError -> log.debug("记录错误性能指标失败", perfError)
            );
        } catch (Exception e) {
            log.debug("记录错误性能指标异常", e);
        }
    }
    
    /**
     * 创建性能元数据
     */
    private Map<String, Object> createPerformanceMetadata(final ServerWebExchange exchange, 
                                                          final TracingContext context, final boolean success) {
        Map<String, Object> metadata = new java.util.HashMap<>();
        
        ServerHttpRequest request = exchange.getRequest();
        if (request.getMethod() != null) {
            metadata.put("http.method", request.getMethod().name());
        }
        
        metadata.put("http.path", request.getPath().value());
        metadata.put("traceId", context.getTraceId());
        metadata.put("spanId", context.getSpanId());
        metadata.put("success", success);
        
        org.springframework.http.HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        if (statusCode != null) {
            metadata.put("http.status_code", statusCode.value());
        }
        
        String clientIp = getClientIp(request);
        if (clientIp != null) {
            metadata.put("client.ip", clientIp);
        }
        
        return metadata;
    }
    
    /**
     * 创建错误元数据
     */
    private Map<String, Object> createErrorMetadata(final ServerWebExchange exchange, 
                                                    final TracingContext context, final Throwable error) {
        Map<String, Object> metadata = createPerformanceMetadata(exchange, context, false);
        
        metadata.put("error.type", error.getClass().getSimpleName());
        metadata.put("error.message", error.getMessage());
        metadata.put("error.occurred", true);
        
        return metadata;
    }
    
    /**
     * 获取客户端IP地址
     */
    private String getClientIp(final ServerHttpRequest request) {
        // #151：收敛到共享 resolver——转发头仅在直连对端可信时采信，且按右向左走跳取真实客户端
        final String resolved = ClientIpResolver.resolve(request);
        return "unknown".equals(resolved) ? null : resolved;
    }
    
    /**
     * 触发慢请求优化
     */
    private void triggerSlowRequestOptimization(
            final String operationName, final long duration,
            final TracingContext context) {
        // 异步触发性能优化，避免影响主请求流程
        tracingService.triggerPerformanceOptimization()
            .subscribe(
                null,
                error -> log.warn("触发性能优化失败: operation={}, duration={}ms, traceId={}", 
                        operationName, duration, context.getTraceId(), error),
                () -> log.debug("为慢请求触发性能优化: operation={}, duration={}ms, traceId={}", 
                        operationName, duration, context.getTraceId())
            );
    }
}