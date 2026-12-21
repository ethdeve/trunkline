/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.controller;

import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.auth.security.model.JwtPrincipal;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 助手 actor 平台超管判定测试（现场缺陷：admin 问「多租户怎么建」被当成非超管）。
 *
 * <p>旧写法依赖社区版从不签发的 PLATFORM_ADMIN 预留角色，真超管恒 false；
 * 现按 tenantRoles claim 作用域判定，与 FixedRoleAuthorizationManager 同口径。</p>
 *
 * @author Trunkline Team
 */
class AssistantControllerActorTest {

    private static JwtPrincipal principal(final List<String> roles, final Map<String, Object> claims) {
        return new JwtPrincipal("admin", "test", roles,
                LocalDateTime.now(), LocalDateTime.now().plusHours(1), claims);
    }

    @Test
    void flatAdminWithoutTenantRolesIsGlobalAdmin() {
        // 社区版/旧令牌：无 tenantRoles claim，扁平 ADMIN 即平台超管（零回归）
        final JwtPrincipal p = principal(List.of("ADMIN"), Map.of());
        assertTrue(AssistantController.isGlobalAdmin(p, true));
    }

    @Test
    void globalBindingAdminIsGlobalAdmin() {
        // 企业版新令牌：全局绑定 {t:"*",r:"ADMIN"} 是平台超管
        final JwtPrincipal p = principal(List.of("ADMIN"),
                Map.of("tenantRoles", List.of(Map.of("t", "*", "r", "ADMIN"))));
        assertTrue(AssistantController.isGlobalAdmin(p, true));
    }

    @Test
    void tenantLevelAdminIsNotGlobalAdmin() {
        // 租户级 {t:"t1",r:"ADMIN"} 即便扁平角色是 admin 也不是平台超管（越权收窄）
        final JwtPrincipal p = principal(List.of("ADMIN"),
                Map.of("tenantRoles", List.of(Map.of("t", "t1", "r", "ADMIN"))));
        assertFalse(AssistantController.isGlobalAdmin(p, true));
    }

    @Test
    void nonAdminIsNeverGlobalAdmin() {
        final JwtPrincipal p = principal(List.of("USER"), Map.of());
        assertFalse(AssistantController.isGlobalAdmin(p, false));
        assertFalse(AssistantController.isGlobalAdmin(null, true));
    }
}
