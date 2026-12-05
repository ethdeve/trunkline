/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import org.unreal.modelrouter.auth.security.config.properties.JwtConfig;
import org.unreal.modelrouter.auth.security.config.properties.SecurityProperties;
import org.unreal.modelrouter.auth.security.ratelimit.LoginBruteForceGuard;
import org.unreal.modelrouter.auth.security.service.AccountManager;
import org.unreal.modelrouter.auth.security.service.JwtPersistenceService;
import org.unreal.modelrouter.auth.security.service.JwtTokenRefreshService;
import org.unreal.modelrouter.common.dto.LoginRequest;
import org.unreal.modelrouter.common.exception.ApiException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * JwtAuthController 登录保护接线单测（P14）。
 *
 * <p>守卫是 {@code @Autowired(required=false)} 私有字段，{@code @InjectMocks} 不会注入，
 * 故显式 {@link ReflectionTestUtils} 设置。锁定时必须：429 原样透出、不计失败、不碰凭据校验；
 * 凭据失败要 recordFailure；成功要 recordSuccess。</p>
 */
@ExtendWith(MockitoExtension.class)
class JwtAuthLoginBruteForceTest {

    @Mock
    private JwtTokenRefreshService tokenRefreshService;
    @Mock
    private AccountManager accountManager;
    @Mock
    private SecurityProperties securityProperties;
    @Mock
    private JwtPersistenceService jwtPersistenceService;
    @Mock
    private LoginBruteForceGuard guard;

    private JwtAuthController controller;

    private final LoginRequest request = new LoginRequest();

    @BeforeEach
    void setUp() {
        controller = new JwtAuthController(tokenRefreshService, accountManager, securityProperties);
        ReflectionTestUtils.setField(controller, "jwtPersistenceService", jwtPersistenceService);
        ReflectionTestUtils.setField(controller, "loginBruteForceGuard", guard);
        request.setUsername("alice");
        request.setPassword("secret");
        // lenient：锁定期内 429 的用例走不到 getJwt()，Mockito strict 会误报 UnnecessaryStubbing
        JwtConfig jwtConfig = new JwtConfig();
        jwtConfig.setExpirationMinutes(60);
        org.mockito.Mockito.lenient().when(securityProperties.getJwt()).thenReturn(jwtConfig);
    }

    @Test
    @DisplayName("锁定期内：429 原样透出，不计失败、不校验凭据")
    void lockedPassesThrough429() {
        ApiException locked = ApiException.of("RATE_LIMITED_LOGIN", "请在 5 秒后重试");
        when(guard.checkNotLocked(eq("alice"), any())).thenReturn(Mono.error(locked));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/auth/jwt/login").build());

        StepVerifier.create(controller.login(request, exchange))
                .expectErrorSatisfies(ex -> {
                    assertEquals("RATE_LIMITED_LOGIN", ((ApiException) ex).getErrorCode());
                    assertEquals(locked.getMessage(), ex.getMessage());
                })
                .verify();
        verify(guard, never()).recordFailure(anyString(), anyString());
        verify(accountManager, never()).authenticateAndGenerateToken(
                any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("凭据失败：recordFailure 累计一次，错误包成 LOGIN_FAILED（500）")
    void authFailureRecordsFailure() {
        when(guard.checkNotLocked(eq("alice"), any())).thenReturn(Mono.empty());
        when(accountManager.authenticateAndGenerateToken(
                anyString(), anyString(), any(), any(), any()))
                .thenReturn(Mono.error(new RuntimeException("用户名或密码错误")));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/auth/jwt/login").build());

        StepVerifier.create(controller.login(request, exchange))
                .expectErrorSatisfies(ex -> {
                    org.junit.jupiter.api.Assertions.assertTrue(ex instanceof ApiException);
                    assertEquals("LOGIN_FAILED", ((ApiException) ex).getErrorCode());
                })
                .verify();
        verify(guard, times(1)).recordFailure(eq("alice"), any());
    }

    @Test
    @DisplayName("登录成功：recordSuccess 清零账号维度计数")
    void loginSuccessRecordsSuccess() {
        when(guard.checkNotLocked(eq("alice"), any())).thenReturn(Mono.empty());
        when(accountManager.authenticateAndGenerateToken(
                anyString(), anyString(), any(), any(), any())).thenReturn(Mono.just("jwt-token"));
        when(tokenRefreshService.saveTokenMetadata(anyString(), anyString(), any(), any(), any()))
                .thenReturn(Mono.empty());
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/auth/jwt/login").build());

        StepVerifier.create(controller.login(request, exchange))
                .expectNextMatches(r -> r.isSuccess())
                .verifyComplete();
        verify(guard, times(1)).recordSuccess(eq("alice"), any());
        verify(guard, never()).recordFailure(anyString(), anyString());
    }
}
