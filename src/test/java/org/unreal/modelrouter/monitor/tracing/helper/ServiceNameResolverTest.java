package org.unreal.modelrouter.monitor.tracing.helper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.RequestPath;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.unreal.modelrouter.monitor.tracing.config.TracingConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * ServiceNameResolver 单元测试（P9-1 服务名分层 + P9-2 可读操作名）。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ServiceNameResolver 单元测试")
class ServiceNameResolverTest {

    private ServiceNameResolver serviceNameResolver;

    @Mock
    private TracingConfiguration tracingConfiguration;

    @Mock
    private ServerHttpRequest request;

    @Mock
    private RequestPath requestPath;

    @BeforeEach
    void setUp() {
        lenient().when(tracingConfiguration.getServiceName()).thenReturn(ServiceNameResolver.SERVICE_GATEWAY);
        serviceNameResolver = new ServiceNameResolver(tracingConfiguration);
    }

    private void setupRequestPath(String path) {
        when(requestPath.value()).thenReturn(path);
        when(request.getPath()).thenReturn(requestPath);
    }

    @Test
    @DisplayName("业务转发路径 /v1/** → gateway")
    void resolveServiceName_shouldReturnGatewayForV1() {
        setupRequestPath("/v1/chat/completions");
        assertEquals(ServiceNameResolver.SERVICE_GATEWAY, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("管理 API /api/** → console")
    void resolveServiceName_shouldReturnConsoleForApi() {
        setupRequestPath("/api/v1/models");
        assertEquals(ServiceNameResolver.SERVICE_CONSOLE, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("运维端点 /actuator/** → console")
    void resolveServiceName_shouldReturnConsoleForActuator() {
        setupRequestPath("/actuator/health");
        assertEquals(ServiceNameResolver.SERVICE_CONSOLE, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("/admin/api/** → console")
    void resolveServiceName_shouldReturnConsoleForAdminApi() {
        setupRequestPath("/admin/api/services");
        assertEquals(ServiceNameResolver.SERVICE_CONSOLE, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("静态资源 JS → web")
    void resolveServiceName_shouldReturnWebForJsFiles() {
        setupRequestPath("/admin/assets/index.js");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("静态资源 CSS → web")
    void resolveServiceName_shouldReturnWebForCssFiles() {
        setupRequestPath("/admin/styles/main.css");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("静态资源图片 → web")
    void resolveServiceName_shouldReturnWebForImages() {
        setupRequestPath("/admin/images/logo.png");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("静态资源 SVG → web")
    void resolveServiceName_shouldReturnWebForSvg() {
        setupRequestPath("/admin/icons/icon.svg");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("静态资源字体 → web")
    void resolveServiceName_shouldReturnWebForFonts() {
        setupRequestPath("/admin/fonts/roboto.woff2");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("SPA 路由 → web")
    void resolveServiceName_shouldReturnWebForSpaRoutes() {
        setupRequestPath("/admin/tracing/search");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("favicon → web")
    void resolveServiceName_shouldReturnWebForFavicon() {
        setupRequestPath("/favicon.ico");
        assertEquals(ServiceNameResolver.SERVICE_WEB, serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("其他路径使用配置服务名")
    void resolveServiceName_shouldUseConfiguredDefaultForOtherPaths() {
        when(tracingConfiguration.getServiceName()).thenReturn("configured-gateway");
        setupRequestPath("/other/path");
        assertEquals("configured-gateway", serviceNameResolver.resolveServiceName(request));
    }

    @Test
    @DisplayName("判断静态资源 - JS 文件")
    void isStaticResource_shouldReturnTrueForJs() {
        assertTrue(serviceNameResolver.isStaticResource("/path/to/file.js"));
    }

    @Test
    @DisplayName("判断静态资源 - Assets 目录")
    void isStaticResource_shouldReturnTrueForAssetsPath() {
        assertTrue(serviceNameResolver.isStaticResource("/admin/assets/logo.png"));
    }

    @Test
    @DisplayName("判断静态资源 - API 路径返回 false")
    void isStaticResource_shouldReturnFalseForApiPath() {
        assertFalse(serviceNameResolver.isStaticResource("/api/v1/models"));
    }

    @Test
    @DisplayName("构建操作名称 - GET 请求")
    void buildOperationName_shouldBuildCorrectNameForGet() {
        setupRequestPath("/api/v1/models");
        when(request.getMethod()).thenReturn(HttpMethod.GET);
        assertEquals("GET /api/v1/models", serviceNameResolver.buildOperationName(request));
    }

    @Test
    @DisplayName("构建操作名称 - 带查询参数")
    void buildOperationName_shouldRemoveQueryParams() {
        setupRequestPath("/api/v1/models?filter=active&limit=10");
        when(request.getMethod()).thenReturn(HttpMethod.GET);
        assertEquals("GET /api/v1/models", serviceNameResolver.buildOperationName(request));
    }

    @Test
    @DisplayName("构建操作名称 - null 方法")
    void buildOperationName_shouldHandleNullMethod() {
        setupRequestPath("/test/path");
        when(request.getMethod()).thenReturn(null);
        assertEquals("UNKNOWN /test/path", serviceNameResolver.buildOperationName(request));
    }

    @Test
    @DisplayName("构建操作名称 - 实例更新写操作转可读名")
    void buildOperationName_shouldUseReadableNameForInstanceUpdate() {
        setupRequestPath("/api/config/instance/chat/10");
        when(request.getMethod()).thenReturn(HttpMethod.PUT);
        assertEquals("config.instance.update", serviceNameResolver.buildOperationName(request));
    }

    @Test
    @DisplayName("构建操作名称 - /admin 代理前缀同样转可读名")
    void buildOperationName_shouldStripAdminPrefix() {
        setupRequestPath("/admin/api/auth/api-keys/abc/rotate");
        when(request.getMethod()).thenReturn(HttpMethod.POST);
        assertEquals("apikey.rotate", serviceNameResolver.buildOperationName(request));
    }

    @Test
    @DisplayName("构建操作名称 - 未登记写操作回落原始名")
    void buildOperationName_shouldFallbackForUnknownWrite() {
        setupRequestPath("/api/config/unknown/action");
        when(request.getMethod()).thenReturn(HttpMethod.POST);
        assertEquals("POST /api/config/unknown/action", serviceNameResolver.buildOperationName(request));
    }
}
