/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.persistence.jpa.entity.LoginGuardConfigEntity;
import org.unreal.modelrouter.persistence.jpa.repository.LoginGuardConfigRepository;
import reactor.core.publisher.Mono;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LoginGuardConfigService 单测（P14）：落库/热改/审计/解锁参数校验/读库失败 fail-soft。
 */
@ExtendWith(MockitoExtension.class)
class LoginGuardConfigServiceTest {

    @Mock
    private LoginGuardConfigRepository repository;
    @Mock
    private LoginBruteForceGuard guard;
    @Mock
    private ExtendedSecurityAuditService auditService;

    private LoginGuardConfigService service;

    @BeforeEach
    void setUp() {
        service = new LoginGuardConfigService(repository, guard, auditService);
    }

    @Test
    @DisplayName("seedIfEmpty：表空时写 YAML 默认值（updatedBy=system），不热改 guard")
    void seedWhenEmpty() {
        when(guard.settings()).thenReturn(new LoginGuardSettings(5, 30, 15, 15));
        when(repository.findAll()).thenReturn(List.of());
        service.seedIfEmpty();
        ArgumentCaptor<LoginGuardConfigEntity> captor = ArgumentCaptor.forClass(LoginGuardConfigEntity.class);
        verify(repository).save(captor.capture());
        assertEquals(LoginGuardConfigEntity.DEFAULT_ID, captor.getValue().getConfigId());
        assertEquals(5, captor.getValue().getMaxFailuresPerPrincipal());
        assertEquals("system", captor.getValue().getUpdatedBy());
        assertNotNull(captor.getValue().getUpdatedAt());
        verify(guard, never()).applySettings(any());
    }

    @Test
    @DisplayName("seedIfEmpty：表已有值则推给 guard（库为准），不重复写库")
    void seedFromDb() {
        LoginGuardConfigEntity existing = LoginGuardConfigEntity.builder()
                .configId(LoginGuardConfigEntity.DEFAULT_ID)
                .maxFailuresPerPrincipal(9).maxFailuresPerIp(50).windowMinutes(5).lockMinutes(3)
                .updatedBy("admin").build();
        when(guard.settings()).thenReturn(new LoginGuardSettings(5, 30, 15, 15));
        when(repository.findAll()).thenReturn(List.of(existing));
        service.seedIfEmpty();
        verify(guard).applySettings(new LoginGuardSettings(9, 50, 5, 3));
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("seedIfEmpty：读库抛异常不阻断，保持 YAML 默认值")
    void seedReadFailureDoesNotBlock() {
        when(guard.settings()).thenReturn(new LoginGuardSettings(5, 30, 15, 15));
        when(repository.findAll()).thenThrow(new RuntimeException("db down"));
        service.seedIfEmpty(); // 不抛
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("update：写库 + 热改 + LOGIN_GUARD_CONFIG_CHANGED 审计")
    void updateAppliesAndAudits() {
        when(guard.settings()).thenReturn(new LoginGuardSettings(5, 30, 15, 15));
        when(repository.findAll()).thenReturn(List.of());
        when(auditService.auditSecurityEvent(anyString(), anyString(), nullable(String.class),
                nullable(String.class))).thenReturn(Mono.empty());
        LoginGuardConfigService.ConfigView view = service.update(new LoginGuardSettings(3, 9, 5, 5), "admin");
        assertEquals(3, view.maxFailuresPerPrincipal());
        verify(repository).save(any(LoginGuardConfigEntity.class));
        verify(guard).applySettings(new LoginGuardSettings(3, 9, 5, 5));
        verify(auditService).auditSecurityEvent(eq("LOGIN_GUARD_CONFIG_CHANGED"),
                anyString(), eq("admin"), nullable(String.class));
    }

    @Test
    @DisplayName("unlock：清计数 + LOGIN_GUARD_UNLOCKED 审计，回传清除数")
    void unlockAudits() {
        when(guard.unlock("alice", "1.1.1.1")).thenReturn(2);
        when(auditService.auditSecurityEvent(anyString(), anyString(), nullable(String.class),
                nullable(String.class))).thenReturn(Mono.empty());
        assertEquals(2, service.unlock("alice", "1.1.1.1", "admin"));
        verify(auditService).auditSecurityEvent(eq("LOGIN_GUARD_UNLOCKED"),
                anyString(), eq("admin"), nullable(String.class));
    }

    @Test
    @DisplayName("validated：四个阈值缺一即 400；阈值 <1 即 400；合法值放行")
    void validated() {
        assertThrows(ApiException.class, () -> LoginGuardConfigService.validated(null, 30, 15, 15));
        assertThrows(ApiException.class, () -> LoginGuardConfigService.validated(0, 30, 15, 15));
        assertThrows(ApiException.class, () -> LoginGuardConfigService.validated(5, 30, -1, 15));
        LoginGuardSettings ok = LoginGuardConfigService.validated(5, 30, 15, 15);
        assertEquals(new LoginGuardSettings(5, 30, 15, 15), ok);
    }

    @Test
    @DisplayName("lockedPrincipals：透传 guard 的被锁快照")
    void lockedPassthrough() {
        when(guard.snapshotLocked()).thenReturn(List.of(
                new LoginBruteForceGuard.LockedPrincipal("account", "alice", "1.1.1.1", 0L, 60L)));
        assertEquals(1, service.lockedPrincipals().size());
    }
}
