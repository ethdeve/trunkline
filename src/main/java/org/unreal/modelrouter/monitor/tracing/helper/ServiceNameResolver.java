package org.unreal.modelrouter.monitor.tracing.helper;

import lombok.RequiredArgsConstructor;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.monitor.tracing.config.TracingConfiguration;

/**
 * 服务名称解析器（P9-1，上游 3.8.8 #1153 思路借鉴）。
 *
 * <p>按路径把请求分成三类服务，避免一条链路的子 span 把入口服务名覆盖掉：</p>
 * <ul>
 *   <li>{@code gateway} —— 业务转发（{@code /v1/**}），含选实例与上游调用；</li>
 *   <li>{@code console} —— 控制台与管理 API（{@code /api/**}、{@code /actuator/**}、
 *       {@code /admin/api/**}）；</li>
 *   <li>{@code web} —— 前端静态资源与 SPA 页面路由。</li>
 * </ul>
 *
 * <p>其他路径使用配置的服务名，默认 {@code gateway}。</p>
 *
 * @author Trunkline Team
 */
@Component
@RequiredArgsConstructor
public class ServiceNameResolver {

    public static final String SERVICE_GATEWAY = "gateway";
    public static final String SERVICE_CONSOLE = "console";
    public static final String SERVICE_WEB = "web";

    private final TracingConfiguration tracingConfiguration;

    /**
     * 根据请求路径判断服务名称。
     *
     * @param request HTTP 请求
     * @return 服务名称
     */
    public String resolveServiceName(final ServerHttpRequest request) {
        final String path = request != null && request.getPath() != null
            ? request.getPath().value() : null;
        if (path == null || path.isEmpty()) {
            return configuredServiceName();
        }

        // 静态资源（favicon.ico 归 web）
        if (isWebResource(path)) {
            return SERVICE_WEB;
        }

        // 控制台代理 API 优先于 SPA 路由判断
        if (path.startsWith("/admin/api/")) {
            return SERVICE_CONSOLE;
        }

        // 业务转发入口
        if (path.startsWith("/v1/") || "/v1".equals(path)) {
            return SERVICE_GATEWAY;
        }

        // 管理 API 与运维端点
        if (path.startsWith("/api/") || path.startsWith("/actuator/")) {
            return SERVICE_CONSOLE;
        }

        // SPA 页面路由（实际返回 index.html）
        if (path.startsWith("/admin/") || "/".equals(path)) {
            return SERVICE_WEB;
        }

        return configuredServiceName();
    }

    /**
     * 判断是否为前端静态资源。
     */
    public boolean isStaticResource(final String path) {
        return isWebResource(path);
    }

    /**
     * 构建操作名称：写方法映射为可读名，其余保持「方法 + 路径」。
     */
    public String buildOperationName(final ServerHttpRequest request) {
        final String method = request != null && request.getMethod() != null
            ? request.getMethod().name() : "UNKNOWN";
        String path = request != null && request.getPath() != null
            ? request.getPath().value() : "";
        if (path == null) {
            path = "";
        }
        final int queryIndex = path.indexOf('?');
        if (queryIndex >= 0) {
            path = path.substring(0, queryIndex);
        }

        final String readable = ConsoleOperationNames.resolve(method, path);
        if (readable != null) {
            return readable;
        }
        return method + " " + path;
    }

    private String configuredServiceName() {
        final String configured = tracingConfiguration != null ? tracingConfiguration.getServiceName() : null;
        return configured != null && !configured.isBlank() ? configured : SERVICE_GATEWAY;
    }

    private boolean isWebResource(final String path) {
        return path.startsWith("/admin/assets/")
               || path.contains("/assets/")
               || path.endsWith(".js") || path.endsWith(".css")
               || path.endsWith(".html") || path.endsWith(".ico")
               || path.endsWith(".png") || path.endsWith(".jpg")
               || path.endsWith(".svg") || path.endsWith(".map")
               || path.endsWith(".woff") || path.endsWith(".woff2")
               || path.endsWith(".ttf");
    }
}
