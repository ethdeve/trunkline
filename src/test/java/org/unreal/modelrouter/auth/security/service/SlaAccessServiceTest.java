/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.authentication.impl.DefaultJwtTokenValidator;
import org.unreal.modelrouter.persistence.jpa.entity.SlaBootstrapTokenEntity;
import org.unreal.modelrouter.persistence.jpa.entity.SlaRefreshTokenEntity;
import org.unreal.modelrouter.persistence.jpa.entity.SlaServiceAccountEntity;
import org.unreal.modelrouter.persistence.jpa.repository.JwtAccountRepository;
import org.unreal.modelrouter.persistence.jpa.repository.SlaBootstrapTokenRepository;
import org.unreal.modelrouter.persistence.jpa.repository.SlaRefreshTokenRepository;
import org.unreal.modelrouter.persistence.jpa.repository.SlaServiceAccountRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P17 SLA 凭据链路单测。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("SlaAccessService 凭据换取")
class SlaAccessServiceTest {

    @Mock private SlaServiceAccountRepository accountRepository;
    @Mock private SlaBootstrapTokenRepository bootstrapTokenRepository;
    @Mock private SlaRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtAccountRepository jwtAccountRepository;
    @Mock private ObjectProvider<DefaultJwtTokenValidator> tokenValidatorProvider;
    @Mock private DefaultJwtTokenValidator tokenValidator;
    @Mock private SecurityAuditService securityAuditService;

    private SlaAccessService service;

    @BeforeEach
    void setUp() {
        service = new SlaAccessService(accountRepository, bootstrapTokenRepository,
                refreshTokenRepository, jwtAccountRepository, tokenValidatorProvider,
                securityAuditService, new ObjectMapper());
        when(tokenValidatorProvider.getIfAvailable()).thenReturn(tokenValidator);
        when(tokenValidator.generateToken(anyString(), anyList(), anyMap())).thenReturn("jwt-token");
        when(securityAuditService.recordEvent(any())).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("bootstrap 换出 JWT 与 refresh 明文，令牌被原子标记已用")
    void bootstrapExchangesCredentials() {
        final SlaServiceAccountEntity account = SlaServiceAccountEntity.builder()
                .accountId("acct-1").name("builder").roleTemplate("SLA_READONLY")
                .enabled(true).createdAt(LocalDateTime.now()).build();
        final SlaBootstrapTokenEntity token = SlaBootstrapTokenEntity.builder()
                .tokenId("token-1").accountId("acct-1").tokenHash("hash")
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .createdAt(LocalDateTime.now()).build();

        when(bootstrapTokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(accountRepository.findById("acct-1")).thenReturn(Optional.of(account));
        when(bootstrapTokenRepository.markUsed(anyString(), any())).thenReturn(1);
        when(jwtAccountRepository.findByUsername("sla:builder")).thenReturn(Optional.empty());

        StepVerifier.create(service.bootstrap("raw-token", "127.0.0.1"))
                .assertNext(result -> {
                    assertNotNull(result.accessToken());
                    assertNotNull(result.refreshToken());
                    assertNotEquals("hash", result.refreshToken(), "refresh 明文不得落库");
                })
                .verifyComplete();

        verify(bootstrapTokenRepository).markUsed(anyString(), any());
        verify(refreshTokenRepository).save(any(SlaRefreshTokenEntity.class));
        verify(securityAuditService).recordEvent(any());
    }

    @Test
    @DisplayName("并发双花：条件 UPDATE 返回 0 时拒绝")
    void bootstrapRejectsDoubleSpend() {
        final SlaBootstrapTokenEntity token = SlaBootstrapTokenEntity.builder()
                .tokenId("token-2").accountId("acct-1").tokenHash("hash")
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .createdAt(LocalDateTime.now()).build();
        when(bootstrapTokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(accountRepository.findById("acct-1")).thenReturn(Optional.of(
                SlaServiceAccountEntity.builder().accountId("acct-1").name("builder")
                        .roleTemplate("SLA_READONLY").enabled(true).build()));
        when(bootstrapTokenRepository.markUsed(anyString(), any())).thenReturn(0);

        StepVerifier.create(service.bootstrap("raw-token", "127.0.0.1"))
                .expectErrorMatches(e -> e.getMessage() != null && e.getMessage().contains("已被使用"))
                .verify();
    }
}
