/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.unreal.modelrouter.auth.security.service.SlaAccessService;
import org.unreal.modelrouter.auth.security.util.ClientIpUtils;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import reactor.core.publisher.Mono;

/**
 * SLA 接入凭据换取入口（P17）。
 *
 * <p>专门给外部机器主体用，不面向人：没有密码、没有用户名，只有一次性接入令牌与长期 refresh
 * 凭据。两条端点在 SecurityConfiguration 里显式 permitAll、在 ExcludedPathsConfig 里同步排除，
 * 否则调用方还没拿到凭据就先吃 401（上游真机才暴露的坑）。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth/sla")
@Tag(name = "SLA 接入", description = "外部机器主体的凭据换取（一次性令牌 → 长期刷新）")
public class SlaAuthController {

    private final SlaAccessService slaAccessService;

    /** bootstrap 请求体：明文一次性令牌。 */
    public record BootstrapRequest(String token) {
    }

    /** refresh 请求体：明文刷新凭据。 */
    public record RefreshRequest(String refreshToken) {
    }

    @PostMapping("/bootstrap")
    @Operation(summary = "一次性令牌换访问令牌与刷新凭据",
            description = "令牌只能用一次；响应里的 refreshToken 只返回一次，请立即落盘")
    public Mono<RouterResponse<SlaAccessService.BootstrapResult>> bootstrap(
            @RequestBody final BootstrapRequest request, final ServerWebExchange exchange) {
        final String clientIp = ClientIpUtils.getClientIpAddress(exchange);
        return slaAccessService.bootstrap(request == null ? null : request.token(), clientIp)
                .map(result -> RouterResponse.success(result));
    }

    @PostMapping("/refresh")
    @Operation(summary = "刷新凭据换新访问令牌",
            description = "滚动续期；凭据被吊销或越过绝对有效期后立即失效")
    public Mono<RouterResponse<SlaAccessService.RefreshResult>> refresh(
            @RequestBody final RefreshRequest request, final ServerWebExchange exchange) {
        final String clientIp = ClientIpUtils.getClientIpAddress(exchange);
        return slaAccessService.refresh(request == null ? null : request.refreshToken(), clientIp)
                .map(result -> RouterResponse.success(result));
    }
}
