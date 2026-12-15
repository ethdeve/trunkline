package org.unreal.modelrouter.auth.security.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据脱敏排除路径契约（v3.2.0 设计裁决）.
 *
 * <p>PII 主战场是聊天调用历史/日志/追踪记录，经
 * {@code SanitizationService.sanitizeForStorage} 处理；
 * ResponseSanitizationFilter 只作用于未排除的 HTTP JSON 响应，
 * 且必须排除管理台与 AI 实时路径。</p>
 */
@DisplayName("ExcludedPathsConfig 脱敏排除路径")
class ExcludedPathsConfigTest {

    @ParameterizedTest(name = "[{index}] 管理台路径应排除网关响应脱敏: {0}")
    @ValueSource(strings = {
            "/api/config/quota",
            "/api/config/sanitization",
            "/api/monitoring/quota/usage",
            "/api/auth/api-keys/key-1/quota",
            "/api/call-history/list",
            "/api/security/audit/extended",
            "/admin/index.html"
    })
    void adminPaths_shouldBeExcludedFromGatewayMasking(String path) {
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded(path),
                path + " 不应被网关响应脱敏改写");
    }

    @ParameterizedTest(name = "[{index}] AI 实时路径应排除网关响应脱敏: {0}")
    @ValueSource(strings = {
            "/api/v1/chat/completions",
            "/api/v1/embeddings",
            "/v1/messages",
            "/v1/models"
    })
    void aiRealtimePaths_shouldBeExcludedFromGatewayMasking(String path) {
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded(path),
                path + " 不应被网关响应脱敏改写（客户端模型输出完整性）");
    }

    @ParameterizedTest(name = "[{index}] 运维端点应排除: {0}")
    @ValueSource(strings = {
            "/actuator/health",
            "/swagger-ui/index.html",
            "/v3/api-docs",
            "/favicon.ico"
    })
    void opsPaths_shouldBeExcluded(String path) {
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded(path));
    }

    @Test
    @DisplayName("认证排除与脱敏排除语义独立：登录路径认证排除，且脱敏也排除")
    void authLogin_isBothAuthAndMaskExcluded() {
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/api/auth/jwt/login"));
        // /api/ 前缀已覆盖
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded("/api/auth/jwt/login"));
    }

    @Test
    @DisplayName("P1：/ws/** 不得排除认证（监控 WebSocket 需校验 token）")
    void wsPaths_mustNotBeAuthExcluded() {
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/ws/routing-monitor"),
                "/ws/** 应由 Spring Security 认证保护，不得进入认证排除列表");
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/ws/circuit-breaker-monitor"));
    }

    @Test
    @DisplayName("P1：/api/health-status/** 不得排除认证")
    void healthStatusSse_mustNotBeAuthExcluded() {
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/api/health-status/stream"));
    }

    @Test
    @DisplayName("P1：/docs-res/** 不得排除认证（帮助文档正文只能经 OPS 鉴权接口读取）")
    void docsResPaths_mustNotBeAuthExcluded() {
        // 【2026-11-10】原 /docs-res/** 匿名放行 + 静态映射 classpath:/docs/，
        // 任何人无需权限即可下载全部 zh/en .md 帮助正文（实测返回 200），
        // 绕过 /api/docs/content 的角色鉴权。帮助中心已收紧为仅运维/管理员，
        // 该静态直读通道整体移除，此处防止其被重新加入认证排除列表。
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/docs-res/zh/index.md"),
                "帮助文档正文不得匿名直读");
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/docs-res/en/system/global.md"));
    }

    @Test
    @DisplayName("设计说明：记录侧脱敏不依赖本过滤器排除列表")
    void recordSideSanitization_isIndependentOfExcludedPaths() {
        // 契约文档化：调用历史 SUMMARY 走 sanitizeForStorage，即使路径被排除也应脱敏
        // （此处仅断言排除列表不会误伤「非 HTTP 记录」场景的概念边界）
        assertFalse(ExcludedPathsConfig.isDataMaskExcluded("call-history:record:summary"));
    }

    @ParameterizedTest(name = "#834 反证：近似路径不得被裸前缀误放行: {0}")
    @ValueSource(strings = {
            "/healthz", "/healthcheck", "/actuatorx", "/metricsx",
            "/apix", "/administrator", "/webjarsx"
    })
    void prefixLookalikes_mustNotBeAuthExcluded(String path) {
        assertFalse(ExcludedPathsConfig.isAuthExcluded(path),
                path + " 曾被 startsWith 误判为认证排除路径");
    }

    @Test
    @DisplayName("#834 反证：脱敏排除也不再因裸前缀放大")
    void prefixLookalikes_mustNotBeMaskExcluded() {
        assertFalse(ExcludedPathsConfig.isDataMaskExcluded("/healthz"));
        assertFalse(ExcludedPathsConfig.isDataMaskExcluded("/administrator"));
        assertFalse(ExcludedPathsConfig.isDataMaskExcluded("/apix"));
        assertFalse(ExcludedPathsConfig.isDataMaskExcluded("/actuatorx"));
    }

    @Test
    @DisplayName("企业能力探测端点匿名可达：消除登录页预热的 AUTH_MISSING 401 竞态")
    void enterpriseFeaturesProbeIsAnonymous() {
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/api/v1/enterprise/features"),
                "特性探测无敏感数据且登录页需匿名预热，必须从认证过滤器排除，"
                        + "否则匿名预热的 401 会在登录后触发全局登出，造成首屏偶发空数据");
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/api/v1/enterprise/tenants"),
                "租户管理等企业端点仍须认证，匿名放行面只限特性探测一个 GET");
    }

    @Test
    @DisplayName("#834 收紧后合法子路径仍按显式 Ant 模式放行")
    void legitimateSubpathsStillExcluded() {
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/health"));
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/actuator/health/liveness"));
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/actuator/health/readiness"));
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/api/setup/datasource"));
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/admin/index.html"));
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/.well-known/acme-challenge/token"));
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded("/css/app.css"));
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded("/js/main.js"));
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded("/images/logo.png"));
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded("/swagger-ui/index.html"));
        assertTrue(ExcludedPathsConfig.isDataMaskExcluded("/.well-known/acme-challenge/token"));
    }

    @Test
    @DisplayName("#834 docs-public 开启时 /webjarsx 也不得被当成 /webjars 子路径")
    void apiDocsPrefixLookalikeRejected() {
        ExcludedPathsConfig.setApiDocsAuthExcluded(true);
        try {
            assertTrue(ExcludedPathsConfig.isAuthExcluded("/webjars/swagger-ui/index.html"));
            assertTrue(ExcludedPathsConfig.isAuthExcluded("/swagger-ui/index.html"));
            assertFalse(ExcludedPathsConfig.isAuthExcluded("/webjarsx/swagger-ui/index.html"));
            assertFalse(ExcludedPathsConfig.isAuthExcluded("/swagger-uix/index.html"));
        } finally {
            ExcludedPathsConfig.setApiDocsAuthExcluded(false);
        }
    }
}
