/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.auth.security.ratelimit.LoginBruteForceGuard;
import org.unreal.modelrouter.auth.security.ratelimit.LoginGuardConfigService;
import org.unreal.modelrouter.auth.security.ratelimit.LoginGuardSettings;
import org.unreal.modelrouter.common.controller.response.RouterResponse;

import java.util.List;
import java.util.Map;

/**
 * 登录保护配置与解锁接口（P14，上游 3.9.1 issue #1176 移植）。
 *
 * <p>把 {@link LoginBruteForceGuard} 的四个阈值做成可持久化、可热改的运行时配置，
 * 并提供「谁被锁了 / 手动解锁」。URL 权限由固定角色矩阵登记：读 OPS / 写 ADMIN。</p>
 *
 * <p>注意：解锁只清本实例的内存计数。多副本部署时其它副本的计数仍在 —— 这是
 * 「计数不共享」的既有架构限制，不是本接口的疏漏。</p>
 */
@RestController
@RequestMapping("/api/security/login-guard")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "登录保护", description = "登录暴力破解频控的阈值配置与被锁主体管理")
public class LoginGuardController {

    private final LoginGuardConfigService configService;

    /** 当前生效的阈值配置（含最后修改人与时间）。 */
    @GetMapping
    @Operation(summary = "查询登录保护配置", description = "返回当前生效的阈值；首次由 YAML 落库，之后以数据库为准")
    public RouterResponse<LoginGuardConfigService.ConfigView> current() {
        return RouterResponse.success(configService.current());
    }

    /** 修改阈值配置（写库 + 立即热改 + 审计）。 */
    @PutMapping
    @Operation(summary = "修改登录保护配置", description = "四个阈值必须同时提供；非法值返回 400")
    public RouterResponse<LoginGuardConfigService.ConfigView> update(
            @RequestBody final LoginGuardUpdateRequest request,
            final Authentication authentication) {
        final LoginGuardSettings settings = LoginGuardConfigService.validated(
                request.maxFailuresPerPrincipal(), request.maxFailuresPerIp(),
                request.windowMinutes(), request.lockMinutes());
        return RouterResponse.success(configService.update(settings, operatorOf(authentication)));
    }

    /** 当前仍被锁定的主体（按剩余时间升序）。 */
    @GetMapping("/locked")
    @Operation(summary = "查询当前被锁定的主体", description = "只返回仍在锁定窗口内的条目")
    public RouterResponse<List<LoginBruteForceGuard.LockedPrincipal>> locked() {
        return RouterResponse.success(configService.lockedPrincipals());
    }

    /** 手动解除登录锁定（不传参数表示全部解锁）。 */
    @PostMapping("/unlock")
    @Operation(summary = "解除登录锁定", description = "不传参数表示全部解锁；返回清除的计数键数量")
    public RouterResponse<Map<String, Object>> unlock(
            @RequestBody(required = false) final LoginGuardUnlockRequest request,
            final Authentication authentication) {
        final String username = request == null ? null : request.username();
        final String ip = request == null ? null : request.ip();
        final int cleared = configService.unlock(username, ip, operatorOf(authentication));
        return RouterResponse.success(Map.of("cleared", cleared));
    }

    private static String operatorOf(final Authentication authentication) {
        return authentication == null ? "unknown" : authentication.getName();
    }

    /** 修改配置的请求体。 */
    public record LoginGuardUpdateRequest(Integer maxFailuresPerPrincipal, Integer maxFailuresPerIp,
            Integer windowMinutes, Integer lockMinutes) {
    }

    /** 解锁请求体。 */
    public record LoginGuardUnlockRequest(String username, String ip) {
    }
}
