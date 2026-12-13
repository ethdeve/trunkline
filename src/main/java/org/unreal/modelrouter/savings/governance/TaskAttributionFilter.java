/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.unreal.modelrouter.config.core.SavingsProperties;
import reactor.core.publisher.Mono;

/**
 * 任务归因标签注入过滤器（T0.1 / G1）。
 *
 * <p>开关 {@code trunkline.savings.governance.task-attribution.enabled}（C 类，默认 false）
 * 关闭时直接放行、Holder 恒 empty，行为零变化；开启时从请求头取三项标签：
 * {@code X-Task-Id} / {@code X-Business-Line} / {@code X-Feature}，成本中心 OSS 侧恒 null
 * （企业侧由 SSO 组织属性解析后经 {@link TaskAttributionHolder#set} 注入）。</p>
 *
 * <p><b>线程安全</b>：入口在 filter 方法内同步 set，链路完成/取消/出错时
 * {@code doFinally} remove——防线程池复用把标签串到下一个请求（验收断言③）。</p>
 *
 * <p>顺序见 {@link org.unreal.modelrouter.common.filter.FilterOrderContract#TASK_ATTRIBUTION}。</p>
 *
 * @author Trunkline Team
 */
@Component
public class TaskAttributionFilter implements WebFilter, Ordered {

    /** header 名。 */
    static final String H_TASK_ID = "X-Task-Id";
    static final String H_BUSINESS_LINE = "X-Business-Line";
    static final String H_FEATURE = "X-Feature";

    private final SavingsProperties properties;

    public TaskAttributionFilter(final SavingsProperties properties) {
        this.properties = properties;
    }

    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
        if (!properties.isTaskAttributionEnabled()) {
            return chain.filter(exchange);
        }
        final ServerHttpRequest request = exchange.getRequest();
        final TaskAttributionContext context = new TaskAttributionContext(
                clean(request.getHeaders().getFirst(H_TASK_ID)),
                clean(request.getHeaders().getFirst(H_BUSINESS_LINE)),
                clean(request.getHeaders().getFirst(H_FEATURE)),
                null); // costCenter：企业侧 SSO 注入，OSS 恒 null
        TaskAttributionHolder.set(context);
        return chain.filter(exchange).doFinally(signal -> TaskAttributionHolder.remove());
    }

    @Override
    public int getOrder() {
        return org.unreal.modelrouter.common.filter.FilterOrderContract.TASK_ATTRIBUTION;
    }

    private static String clean(final String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }
}
