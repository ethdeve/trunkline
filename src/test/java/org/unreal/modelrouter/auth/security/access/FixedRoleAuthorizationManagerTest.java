/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.access;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.unreal.modelrouter.auth.controller.ApiKeyManagementController;
import org.unreal.modelrouter.auth.controller.JwtTokenController;
import org.unreal.modelrouter.auth.security.model.ApiKeyAuthentication;
import org.unreal.modelrouter.auth.security.model.JwtAuthentication;
import org.unreal.modelrouter.auth.security.model.JwtPrincipal;
import org.unreal.modelrouter.docs.controller.DocsController;
import reactor.core.publisher.Mono;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 固定角色授权管理器测试。
 *
 * <p>行为契约：命中矩阵按级别裁决；未登记且未豁免 fail-closed（仅 ADMIN）；
 * 豁免清单按「已认证」放行；API-Key 主体（ROLE_&lt;SERVICE&gt;）不满足任何管理级别。</p>
 * @author Trunkline Team
 */
@DisplayName("固定角色授权管理器")
class FixedRoleAuthorizationManagerTest {

    private FixedRoleAuthorizationManager manager;

    @BeforeEach
    void setUp() {
        manager = new FixedRoleAuthorizationManager(new FixedRoleAccessPolicy());
    }

    private AuthorizationDecision decide(final Authentication auth, final String method, final String path) {
        final MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.method(org.springframework.http.HttpMethod.valueOf(method), path));
        final org.springframework.security.web.server.authorization.AuthorizationContext context =
                new org.springframework.security.web.server.authorization.AuthorizationContext(exchange, null);
        final AuthorizationDecision decision = manager.check(Mono.just(auth), context).block();
        assertNotNull(decision);
        return decision;
    }

    private JwtAuthentication jwt(final String... roles) {
        final JwtAuthentication auth = new JwtAuthentication("user", "token", List.of(roles));
        auth.setAuthenticated(true);
        return auth;
    }

    @Nested
    @DisplayName("SELF 级：所有登录角色可用")
    class SelfLevel {

        @Test
        @DisplayName("USER 访问我的调用记录导出 → 放行")
        void userCanExportMine() {
            assertTrue(decide(jwt("USER"), "GET", "/api/call-history/mine/export").isGranted());
        }

        @Test
        @DisplayName("USER 访问我的账单 → 放行")
        void userCanReadMyBilling() {
            assertTrue(decide(jwt("USER"), "GET", "/api/billing/my").isGranted());
        }

        @Test
        @DisplayName("P2：AUDITOR 也能读「我的可见租户」——否则切换器恒空、逐租户只读失效")
        void auditorCanReadMyVisibleTenants() {
            assertTrue(decide(jwt("AUDITOR"), "GET", "/api/v1/enterprise/tenants/mine").isGranted(),
                    "AUDITOR 必须能取到自己的可见租户集，否则 X-Tenant-Id 永远回落 default");
        }

        @Test
        @DisplayName("P2：AUDITOR 在 SELF 级放行不等于越权——OPS/ADMIN 独占端点仍拒绝")
        void auditorStillBlockedOnOpsEndpoints() {
            assertFalse(decide(jwt("AUDITOR"), "GET", "/api/token-usage/summary").isGranted(),
                    "团队用量仍归 OPS；AUDITOR 的只读汇总走企业用量总览");
            assertFalse(decide(jwt("AUDITOR"), "POST", "/api/config/providers/x").isGranted(),
                    "AUDITOR 不得有任何写权限");
        }

        @Test
        @DisplayName("我的密钥用量自助端点 → 所有登录角色放行；全局用量端点仍仅 OPS")
        void myQuotaUsageIsSelf() {
            for (final String role : List.of("USER", "OPERATOR", "ADMIN")) {
                assertTrue(decide(jwt(role), "GET", "/api/monitoring/quota/mine/usage").isGranted(),
                        role + " 应能读我的密钥用量");
            }
            // 通用多维用量端点无属主校验，绝不能对员工放行
            assertFalse(decide(jwt("USER"), "GET", "/api/monitoring/quota/usage").isGranted());
        }
    }

    @Nested
    @DisplayName("OPS 级：运维与管理员可用，员工拒绝")
    class OpsLevel {

        @Test
        @DisplayName("USER 访问调用观测 → 拒绝")
        void userDeniedCallHistory() {
            assertFalse(decide(jwt("USER"), "GET", "/api/call-history?keyword=x").isGranted());
        }

        @Test
        @DisplayName("OPERATOR 访问调用观测 → 放行")
        void operatorAllowedCallHistory() {
            assertTrue(decide(jwt("OPERATOR"), "GET", "/api/call-history").isGranted());
        }

        @Test
        @DisplayName("OPERATOR 访问技术总览 → 放行；USER → 拒绝")
        void dashboardLevel() {
            assertTrue(decide(jwt("OPERATOR"), "GET", "/api/dashboard/summary").isGranted());
            assertFalse(decide(jwt("USER"), "GET", "/api/dashboard/summary").isGranted());
        }

        @Test
        @DisplayName("团队用量/部门下拉 → USER 拒绝，OPERATOR 与 ADMIN 放行（回归：URL 未登记时运维 403）")
        void billingTeamEndpointsAreOps() {
            for (final String path : List.of("/api/billing/team", "/api/billing/departments")) {
                assertFalse(decide(jwt("USER"), "GET", path).isGranted(), path);
                assertTrue(decide(jwt("OPERATOR"), "GET", path).isGranted(), path);
                assertTrue(decide(jwt("ADMIN"), "GET", path).isGranted(), path);
            }
        }

        @Test
        @DisplayName("全局密钥视图（全部密钥 / 配额告警 / 配额概览）→ USER 拒绝，OPERATOR 与 ADMIN 放行")
        void globalApiKeyViewsStayOpsOnly() {
            // 这三个接口返回全员密钥与用量（含他人 keyId、描述、用量百分比），
            // 属于「团队」分组；员工自助只能走 /mine 系列（服务端强制按属主过滤）。
            // 故意不豁免给 USER：顶栏徽标也只挂在 ops/admin 可见的菜单项上。
            for (final String path : List.of(
                    "/api/auth/api-keys",
                    "/api/auth/api-keys/quota/alerts",
                    "/api/auth/api-keys/quota/overview")) {
                assertFalse(decide(jwt("USER"), "GET", path).isGranted(), path);
                assertTrue(decide(jwt("OPERATOR"), "GET", path).isGranted(), path);
                assertTrue(decide(jwt("ADMIN"), "GET", path).isGranted(), path);
            }
        }

        @Test
        @DisplayName("内置帮助文档正文 → USER 拒绝，OPERATOR 与 ADMIN 放行（2026-11-10 用户决策）")
        void docsContentOpsOnly() {
            // 帮助中心按控制台菜单组织，面向运维/管理员；普通用户的上手入口是
            // 顶栏问号「接入指南」(/guide) 与「快速上手」(/quickstart)。
            // 回归点：此前 /api/docs/content 在豁免清单里按「已认证即放行」，
            // USER 也能读；现在必须从豁免清单移除并显式登记为 OPS，
            // 否则 USER 依旧在 URL 层被放行（方法级注解拦不住已放行的请求）。
            assertFalse(decide(jwt("USER"), "GET", "/api/docs/content").isGranted());
            assertTrue(decide(jwt("OPERATOR"), "GET", "/api/docs/content").isGranted());
            assertTrue(decide(jwt("ADMIN"), "GET", "/api/docs/content").isGranted());
        }
    }

    @Nested
    @DisplayName("ADMIN 级：仅管理员")
    class AdminLevel {

        @Test
        @DisplayName("OPERATOR 访问账户管理 → 拒绝；ADMIN → 放行")
        void accountManagement() {
            assertFalse(decide(jwt("OPERATOR"), "GET", "/api/security/jwt/accounts").isGranted());
            assertTrue(decide(jwt("ADMIN"), "GET", "/api/security/jwt/accounts").isGranted());
        }
    }

    /**
     * 构造带二维 tenantRoles claim 的 JWT 认证对象：扁平 authority 用 allRoles() 并集
     * （含租户级 ADMIN 的 ROLE_ADMIN），details 挂 JwtPrincipal——与生产链路
     * DefaultJwtTokenValidator 一致，才能测出「扁平相同、作用域不同」的判定差异。
     */
    private JwtAuthentication jwtWithScope(final List<String> flatRoles,
                                           final List<Map<String, Object>> tenantRoles) {
        final JwtAuthentication auth = new JwtAuthentication("scope-user", "token", flatRoles);
        auth.setAuthenticated(true);
        final Map<String, Object> claims = new HashMap<>();
        if (tenantRoles != null) {
            claims.put("tenantRoles", tenantRoles);
        }
        auth.setDetails(new JwtPrincipal(
                "scope-user", "test-issuer", flatRoles, null, null, claims));
        return auth;
    }

    private static Map<String, Object> binding(final String tenant, final String role) {
        final Map<String, Object> m = new HashMap<>();
        m.put("t", tenant);
        m.put("r", role);
        return m;
    }

    @Nested
    @DisplayName("PLATFORM 级：仅全局作用域 ADMIN（平台超管）可管理租户")
    class PlatformLevel {

        private static final String TENANTS = "/api/v1/enterprise/tenants";

        @Test
        @DisplayName("旧格式 ADMIN（无 tenantRoles claim）→ 建/停用租户放行（社区版零回归）")
        void legacyAdminIsPlatformAdmin() {
            final JwtAuthentication auth = jwtWithScope(List.of("ADMIN"), null);
            assertTrue(decide(auth, "GET", TENANTS).isGranted());
            assertTrue(decide(auth, "POST", TENANTS).isGranted());
            assertTrue(decide(auth, "DELETE", TENANTS + "/t2").isGranted());
        }

        @Test
        @DisplayName("全局绑定 {t:*,r:ADMIN} → 放行；混合全局+租户绑定仍放行")
        void globalAdminIsPlatformAdmin() {
            assertTrue(decide(jwtWithScope(List.of("ADMIN"),
                    List.of(binding("*", "ADMIN"))), "POST", TENANTS).isGranted());
            assertTrue(decide(jwtWithScope(List.of("ADMIN"),
                    List.of(binding("*", "ADMIN"), binding("t1", "USER"))),
                    "DELETE", TENANTS + "/t2").isGranted());
        }

        @Test
        @DisplayName("租户级 {t:t1,r:ADMIN} → 建/停用/列表全部 403（核心收紧点）")
        void tenantAdminDeniedOnTenantManagement() {
            // 扁平 authority 仍是 ROLE_ADMIN（allRoles 并集）——证明仅靠扁平角色会误放行
            final JwtAuthentication auth = jwtWithScope(
                    List.of("ADMIN"), List.of(binding("t1", "ADMIN")));
            assertFalse(decide(auth, "GET", TENANTS).isGranted(), "租户管理员不得列出全部租户");
            assertFalse(decide(auth, "POST", TENANTS).isGranted(), "租户管理员不得开通租户");
            assertFalse(decide(auth, "DELETE", TENANTS + "/t2").isGranted(),
                    "租户管理员不得停用别的租户");
        }

        @Test
        @DisplayName("/tenants/mine 仍为 SELF：租户管理员可见自己的租户集（不被 PLATFORM 通配吞掉）")
        void mineStillSelfForTenantAdmin() {
            final JwtAuthentication auth = jwtWithScope(
                    List.of("ADMIN"), List.of(binding("t1", "ADMIN")));
            assertTrue(decide(auth, "GET", TENANTS + "/mine").isGranted());
        }

        @Test
        @DisplayName("AUDITOR / USER / 无 details（API-Key、内部主体）→ 平台端点拒绝，fail-closed")
        void nonGlobalAdminDenied() {
            assertFalse(decide(jwt("AUDITOR"), "POST", TENANTS).isGranted());
            assertFalse(decide(jwt("USER"), "POST", TENANTS).isGranted());
            final ApiKeyAuthentication apiKey =
                    new ApiKeyAuthentication("key-1", "sk-key-1", List.of("chat"));
            apiKey.setAuthenticated(true);
            assertFalse(decide(apiKey, "POST", TENANTS).isGranted());
        }
    }

    @Nested
    @DisplayName("PLATFORM 级：平台总览数据源 statistics（阶段 R 收紧）")
    class PlatformLevelStatistics {

        private static final String STATISTICS = "/api/token-usage/statistics";

        @Test
        @DisplayName("旧格式 ADMIN（无 tenantRoles claim）→ 放行（社区版零回归）")
        void legacyAdminGranted() {
            assertTrue(decide(jwtWithScope(List.of("ADMIN"), null), "GET", STATISTICS).isGranted());
        }

        @Test
        @DisplayName("全局绑定 {t:*,r:ADMIN} → 放行")
        void globalAdminGranted() {
            assertTrue(decide(jwtWithScope(List.of("ADMIN"),
                    List.of(binding("*", "ADMIN"))), "GET", STATISTICS).isGranted());
        }

        @Test
        @DisplayName("租户级 {t:t1,r:ADMIN} → 403（核心收紧点：跨租户聚合是泄漏面）")
        void tenantAdminDenied() {
            assertFalse(decide(jwtWithScope(
                    List.of("ADMIN"), List.of(binding("t1", "ADMIN"))), "GET", STATISTICS).isGranted(),
                    "租户管理员不得读跨租户统计");
        }

        @Test
        @DisplayName("OPERATOR / USER / API-Key → 拒绝（fail-closed）")
        void opsAndApiKeyDenied() {
            assertFalse(decide(jwt("OPERATOR"), "GET", STATISTICS).isGranted());
            assertFalse(decide(jwt("USER"), "GET", STATISTICS).isGranted());
            final ApiKeyAuthentication apiKey =
                    new ApiKeyAuthentication("key-1", "sk-key-1", List.of("chat"));
            apiKey.setAuthenticated(true);
            assertFalse(decide(apiKey, "GET", STATISTICS).isGranted());
        }
    }

    @Nested
    @DisplayName("AUDIT 级：企业跨租户只读汇总，仅 ADMIN + AUDITOR")
    class AuditLevel {

        private static final String PATH = "/api/v1/enterprise/usage/overview";

        @Test
        @DisplayName("AUDITOR 与 ADMIN 放行；USER / OPERATOR 拒绝（不得越权读跨租户金额）")
        void enterpriseUsageOverview() {
            assertTrue(decide(jwt("AUDITOR"), "GET", PATH).isGranted());
            assertTrue(decide(jwt("ADMIN"), "GET", PATH).isGranted());
            assertFalse(decide(jwt("USER"), "GET", PATH).isGranted());
            assertFalse(decide(jwt("OPERATOR"), "GET", PATH).isGranted());
            // AUDITOR 不因新增级别获得任何 fail-closed 端点的管理员权限
            assertFalse(decide(jwt("AUDITOR"), "GET", "/api/unknown/resource").isGranted());
        }
    }

    @Nested
    @DisplayName("未登记端点：fail-closed 仅 ADMIN，豁免清单放行")
    class Unmatched {

        @Test
        @DisplayName("USER 访问未登记端点 → 拒绝；ADMIN → 放行")
        void failClosedForNonAdmin() {
            assertFalse(decide(jwt("USER"), "GET", "/api/unknown/resource").isGranted());
            assertTrue(decide(jwt("ADMIN"), "GET", "/api/unknown/resource").isGranted());
        }

        @Test
        @DisplayName("豁免端点（Token 用量上报）→ 已认证即放行")
        void exemptEndpointsAuthenticatedOnly() {
            assertTrue(decide(jwt("USER"), "POST", "/api/token-usage/record").isGranted());
        }
    }

    @Nested
    @DisplayName("API-Key 主体（ROLE_<SERVICE>）")
    class ApiKeyPrincipal {

        @Test
        @DisplayName("API-Key 不满足任何管理级别（管理面拒绝）")
        void apiKeyDeniedOnManagementSurface() {
            final ApiKeyAuthentication auth =
                    new ApiKeyAuthentication("key-1", "sk-key-1", List.of("chat"));
            auth.setAuthenticated(true);
            assertFalse(decide(auth, "GET", "/api/call-history").isGranted());
        }

        @Test
        @DisplayName("API-Key 打豁免的上报端点 → 放行（摄取链路不破坏）")
        void apiKeyAllowedOnIngestSurface() {
            final ApiKeyAuthentication auth =
                    new ApiKeyAuthentication("key-1", "sk-key-1", List.of("chat"));
            auth.setAuthenticated(true);
            assertTrue(decide(auth, "POST", "/api/token-usage/record").isGranted());
        }
    }

    @Nested
    @DisplayName("异常输入")
    class EdgeCases {

        @Test
        @DisplayName("无认证主体 → 拒绝")
        void emptyAuthenticationDenied() {
            final MockServerWebExchange exchange = MockServerWebExchange.from(
                    MockServerHttpRequest.get("/api/call-history/mine").build());
            final org.springframework.security.web.server.authorization.AuthorizationContext context =
                    new org.springframework.security.web.server.authorization.AuthorizationContext(exchange, null);
            final AuthorizationDecision decision = manager.check(Mono.empty(), context).block();
            assertNotNull(decision);
            assertFalse(decision.isGranted());
        }

        @Test
        @DisplayName("未认证的 JwtAuthentication → 拒绝")
        void unauthenticatedJwtDenied() {
            final JwtAuthentication auth = new JwtAuthentication("raw-token");
            assertFalse(decide(auth, "GET", "/api/call-history/mine").isGranted());
        }
    }

    @Nested
    @DisplayName("P17 SLA 只读机器主体：仅观测面 GET 放行，其余 fail-closed")
    class SlaReadOnly {

        @Test
        @DisplayName("SLA_READONLY 访问观测面 GET → 放行")
        void slaAllowedObservabilityGet() {
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/monitoring/config").isGranted());
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/call-history").isGranted());
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/tracing/trace-1").isGranted());
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/dashboard/summary").isGranted());
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/gateway/info").isGranted());
        }

        @Test
        @DisplayName("S1 已拍板维持可见：SLA 可 GET 告警列表，但不可写状态")
        void slaAlertVisibility() {
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/monitoring/alerts").isGranted());
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/monitoring/alerts/evt-1").isGranted());
            assertFalse(decide(jwt("SLA_READONLY"), "PUT", "/api/monitoring/alerts/evt-1/state").isGranted());
        }

        @Test
        @DisplayName("SLA_READONLY 写操作与未登记观测面 → 全部拒绝")
        void slaDeniedWritesAndUnknownPaths() {
            assertFalse(decide(jwt("SLA_READONLY"), "POST", "/api/monitoring/errors/reset").isGranted());
            assertFalse(decide(jwt("SLA_READONLY"), "PUT", "/api/monitoring/config/enabled?enabled=true").isGranted());
            assertFalse(decide(jwt("SLA_READONLY"), "GET", "/api/tenants").isGranted());
            assertFalse(decide(jwt("SLA_READONLY"), "GET", "/api/accounts").isGranted());
            assertFalse(decide(jwt("SLA_READONLY"), "DELETE", "/api/call-history/1").isGranted());
        }

        @Test
        @DisplayName("正文详情在 URL 层放行只读面，正文裁剪由控制器 ADMIN 门控兜底（双层防线）")
        void detailPathUrlLayerGranted() {
            // /api/call-history/{id}/detail 命中只读前缀，URL 层放行；
            // FULL 正文仍由 ApiCallHistoryController 的 ADMIN-only 分权裁剪（见 ApiCallHistoryControllerRbacTest）。
            assertTrue(decide(jwt("SLA_READONLY"), "GET", "/api/call-history/1/detail").isGranted());
        }

        @Test
        @DisplayName("OPERATOR / ADMIN 既有权限零回归——SLA 裁剪只作用于 SLA 主体")
        void existingRolesUnaffected() {
            assertTrue(decide(jwt("OPERATOR"), "GET", "/api/call-history").isGranted());
            assertTrue(decide(jwt("ADMIN"), "POST", "/api/monitoring/errors/reset").isGranted());
            assertFalse(decide(jwt("USER"), "GET", "/api/monitoring/config").isGranted());
        }
    }

    /**
     * URL 矩阵放行不等于请求能成功：项目启用了方法级安全，控制器上的
     * {@code @PreAuthorize} 是第二道闸门。2026-11-09 的故障正是两道闸门口径不一致
     * （URL=OPS、方法=ADMIN）导致 OPERATOR 403。此处用反射把口径锁死。
     */
    @Nested
    @DisplayName("方法级 @PreAuthorize 与 URL 矩阵一致性")
    class MethodSecurityConsistency {

        @Test
        @DisplayName("全部密钥控制器：全局端点 OPERATOR+ADMIN、自助端点三角色，不得残留仅 ADMIN")
        void apiKeyControllerAnnotationsMatchMatrix() {
            int globalEndpoints = 0;
            int selfEndpoints = 0;
            for (final Method method : ApiKeyManagementController.class.getDeclaredMethods()) {
                final PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
                if (annotation == null) {
                    continue;
                }
                final boolean self = method.getName().equals("getMyApiKeys")
                        || method.getName().equals("revealMyApiKeyValue");
                if (self) {
                    assertEquals("hasAnyRole('USER','OPERATOR','ADMIN')", annotation.value(),
                            method.getName() + " 应维持 SELF");
                    selfEndpoints++;
                } else {
                    assertEquals("hasAnyRole('OPERATOR','ADMIN')", annotation.value(),
                            method.getName() + " 必须与 /api/auth/api-keys/** 的 OPS 级别一致，"
                                    + "否则运维在方法层仍会 403");
                    globalEndpoints++;
                }
            }
            assertEquals(2, selfEndpoints, "两个自助端点必须保留三角色放行");
            assertTrue(globalEndpoints >= 15, "全局密钥端点应全部有方法级注解，实际=" + globalEndpoints);
        }

        @Test
        @DisplayName("自助令牌列表的方法级注解不得把 OPERATOR 排除（豁免清单按已认证放行）")
        void tokenListAnnotationCoversOperator() {
            final Method getTokens = Arrays.stream(JwtTokenController.class.getDeclaredMethods())
                    .filter(m -> m.getName().equals("getTokens"))
                    .findFirst()
                    .orElseThrow();
            final String expr = getTokens.getAnnotation(PreAuthorize.class).value();
            assertTrue(expr.contains("OPERATOR"), "注解=" + expr);
        }

        @Test
        @DisplayName("帮助文档控制器：同步 ResponseEntity 端点禁止挂 @PreAuthorize（会 500），鉴权交给 URL 层 OPS")
        void docsControllerReliesOnUrlPolicyOnly() {
            final Method getContent = Arrays.stream(DocsController.class.getDeclaredMethods())
                    .filter(m -> m.getName().equals("getContent"))
                    .findFirst()
                    .orElseThrow();
            // 本项目开启 @EnableReactiveMethodSecurity，方法级 @PreAuthorize 仅对返回
            // Publisher 的方法生效；DocsController 是同步 ResponseEntity，加了会在真实请求
            // 抛 500（Reactor Context 错误）。角色校验由 /api/docs/content = OPS 的矩阵规则承担。
            assertNull(getContent.getAnnotation(PreAuthorize.class),
                    "同步返回端点不得加方法级注解，否则运维/管理员打开帮助中心会 500");
            assertTrue(new FixedRoleAccessPolicy()
                    .findRule(org.springframework.http.HttpMethod.GET, "/api/docs/content")
                    .orElseThrow().level() == AccessLevel.OPS,
                    "URL 层必须登记为 OPS，否则 OPERATOR 会落回 fail-closed 403");
        }
    }
}
