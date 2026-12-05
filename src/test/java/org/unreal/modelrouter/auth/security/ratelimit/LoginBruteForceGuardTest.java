/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.common.exception.ApiException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LoginBruteForceGuard 算法单测（P14）。
 *
 * <p>直接 new 守卫再用 ReflectionTestUtils 覆盖阈值字段（上游同款写法），
 * 重点锁「双维度阈值 / 锁定 429 / 成功只清账号维度 / 解锁组合语义 / BRUTE_FORCE_ATTEMPT 只发一次」。
 * 时间相关断言不 sleep：把窗口压到 0（立即滚动）或靠 lockMinutes 直接置锁定窗口。</p>
 */
@ExtendWith(MockitoExtension.class)
class LoginBruteForceGuardTest {

    @Mock
    private ExtendedSecurityAuditService auditService;

    private LoginBruteForceGuard newGuard(int principal, int ip, int window, int lock) {
        LoginBruteForceGuard guard = new LoginBruteForceGuard(auditService);
        ReflectionTestUtils.setField(guard, "maxFailuresPerPrincipal", principal);
        ReflectionTestUtils.setField(guard, "maxFailuresPerIp", ip);
        ReflectionTestUtils.setField(guard, "windowMinutes", window);
        ReflectionTestUtils.setField(guard, "lockMinutes", lock);
        return guard;
    }

    /** 打桩审计出口为空完成；跨阈值时 auditBruteForce 会 subscribe 它。 */
    private void stubAudit() {
        when(auditService.auditSecurityEvent(anyString(), anyString(), nullable(String.class),
                nullable(String.class))).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("settings/applySettings：整体替换四参数，无半新半旧")
    void settingsAndApply() {
        LoginBruteForceGuard guard = newGuard(5, 30, 15, 15);
        assertEquals(new LoginGuardSettings(5, 30, 15, 15), guard.settings());
        guard.applySettings(new LoginGuardSettings(3, 9, 5, 5));
        assertEquals(new LoginGuardSettings(3, 9, 5, 5), guard.settings());
    }

    @Test
    @DisplayName("未达阈值：checkNotLocked 为空完成，无审计")
    void belowThresholdPasses() {
        LoginBruteForceGuard guard = newGuard(3, 100, 15, 15);
        guard.recordFailure("alice", "1.1.1.1");
        guard.recordFailure("alice", "1.1.1.1");
        StepVerifier.create(guard.checkNotLocked("alice", "1.1.1.1")).verifyComplete();
        verify(auditService, times(0)).auditSecurityEvent(anyString(), anyString(),
                nullable(String.class), nullable(String.class));
    }

    @Test
    @DisplayName("账号维度跨阈值：锁定 429（RATE_LIMITED_LOGIN，文案带剩余时间），BRUTE_FORCE_ATTEMPT 只发一次")
    void accountThresholdLocks() {
        stubAudit();
        LoginBruteForceGuard guard = newGuard(3, 100, 15, 15);
        guard.recordFailure("alice", "1.1.1.1");
        guard.recordFailure("alice", "1.1.1.1");
        guard.recordFailure("alice", "1.1.1.1"); // 第 3 次刚跨阈值
        verify(auditService, times(1)).auditSecurityEvent(
                eq(AuditEventType.BRUTE_FORCE_ATTEMPT.name()),
                contains("scope=account"), eq("alice"), eq("1.1.1.1"));
        guard.recordFailure("alice", "1.1.1.1"); // 锁定期内不发第二次
        verify(auditService, times(1)).auditSecurityEvent(anyString(), anyString(),
                nullable(String.class), nullable(String.class));
        StepVerifier.create(guard.checkNotLocked("alice", "1.1.1.1"))
                .expectErrorSatisfies(ex -> {
                    assertTrue(ex instanceof ApiException);
                    assertEquals("RATE_LIMITED_LOGIN", ((ApiException) ex).getErrorCode());
                    assertTrue(((ApiException) ex).getMessage().contains("重试"));
                })
                .verify();
    }

    @Test
    @DisplayName("IP 维度跨阈值：换用户名也被锁（防撞库）")
    void ipThresholdLocks() {
        stubAudit();
        LoginBruteForceGuard guard = newGuard(100, 2, 15, 15);
        guard.recordFailure("u1", "2.2.2.2");
        guard.recordFailure("u2", "2.2.2.2");
        verify(auditService).auditSecurityEvent(eq(AuditEventType.BRUTE_FORCE_ATTEMPT.name()),
                contains("scope=ip"), eq("u2"), eq("2.2.2.2"));
        StepVerifier.create(guard.checkNotLocked("u3", "2.2.2.2"))
                .expectError(ApiException.class)
                .verify();
    }

    @Test
    @DisplayName("成功只清账号维度、不清 IP 维度：解锁后 principal 恢复但 ip 计数仍在")
    void successClearsOnlyPrincipal() {
        stubAudit();
        LoginBruteForceGuard guard = newGuard(100, 3, 15, 15);
        guard.recordFailure("a", "3.3.3.3");
        guard.recordFailure("b", "3.3.3.3");
        guard.recordSuccess("a", "3.3.3.3"); // 只清 principal:a
        guard.recordFailure("c", "3.3.3.3"); // IP 第三次 → ip 维度锁定
        StepVerifier.create(guard.checkNotLocked("a", "3.3.3.3"))
                .expectError(ApiException.class)
                .verify();
    }

    @Test
    @DisplayName("snapshotLocked：只返回仍在锁定窗口内的主体")
    void snapshotOnlyLocked() {
        stubAudit();
        LoginBruteForceGuard guard = newGuard(1, 100, 15, 15);
        guard.recordFailure("alice", "4.4.4.4");
        List<LoginBruteForceGuard.LockedPrincipal> locked = guard.snapshotLocked();
        assertEquals(1, locked.size());
        assertEquals("account", locked.get(0).scope());
        assertEquals("alice", locked.get(0).username());
        assertEquals("4.4.4.4", locked.get(0).ip());
    }

    @Test
    @DisplayName("unlock 组合语义：都给解单条、只给用户名解所有 IP、只给 IP 解该 IP")
    void unlockCombinations() {
        LoginBruteForceGuard guard = newGuard(1, 2, 15, 15);
        guard.recordFailure("a", "5.5.5.5");
        guard.recordFailure("a", "6.6.6.6");
        assertEquals(1, guard.unlock("a", "5.5.5.5")); // 只解该组合
        assertEquals(1, guard.snapshotLocked().size()); // a@6 仍锁
        assertEquals(1, guard.unlock("a", null));       // 解 a 的所有 IP
        assertEquals(0, guard.snapshotLocked().size());

        guard.recordFailure("b", "7.7.7.7");
        guard.recordFailure("c", "7.7.7.7"); // ip 维度锁定
        assertEquals(1, guard.unlock(null, "7.7.7.7")); // 解该 IP
    }

    @Test
    @DisplayName("窗口=0：每次失败即滚动新窗口，永不跨阈值（不累计语义）")
    void zeroWindowNeverAccumulates() {
        LoginBruteForceGuard guard = newGuard(2, 100, 0, 15);
        guard.recordFailure("a", "8.8.8.8");
        guard.recordFailure("a", "8.8.8.8");
        StepVerifier.create(guard.checkNotLocked("a", "8.8.8.8")).verifyComplete();
    }
}
