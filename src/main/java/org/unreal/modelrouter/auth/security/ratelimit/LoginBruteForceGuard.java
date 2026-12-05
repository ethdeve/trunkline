/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.ratelimit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.common.exception.ApiException;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 登录失败频控 + 暴力破解审计（P14，上游 3.9.1 issue #697/#1176 移植）。
 *
 * <p>登录端点 {@code POST /api/auth/jwt/login} 此前既不限速也不累计失败次数 ——
 * 全仓没有锁定或退避实现，而 {@link AuditEventType#BRUTE_FORCE_ATTEMPT} 无生产者。
 * 本守卫补两个计数维度，均按「窗口内失败次数」判定，达到阈值即锁定，锁定期内的登录直接 429：</p>
 * <ul>
 *   <li><b>IP + 用户名</b>（默认 5 次 / 15 分钟窗口 / 锁定 15 分钟）：锁定单账号撞库；</li>
 *   <li><b>仅 IP</b>（默认 30 次 / 15 分钟窗口）：防「换用户名继续撞」；阈值刻意更高，
 *       因为 NAT / 办公网共享出口下多个用户名的失败会叠加到同一 IP。</li>
 * </ul>
 *
 * <p><b>参数可热改</b>：启动时 {@code @Value}（{@code trunkline.security.login-bruteforce.*}）
 * 读默认值，随后 {@link LoginGuardConfigService} 用数据库那一行覆盖；控制台改完立即
 * {@link #applySettings} 生效，不清计数、不重启。{@link #snapshotLocked()} 与
 * {@link #unlock(String, String)} 供「登录保护」页展示与解锁。</p>
 *
 * <p><b>状态是单实例内存</b>：多副本部署时每个副本各自计数，跨副本共享计数需 Redis 原子计数，
 * 本次不做（与上游同款限制，诚实边界）。审计事件只在「刚跨过阈值」那一刻发一次，
 * 锁定期内请求在 {@link #checkNotLocked} 就被拒，不会刷屏。</p>
 */
@Slf4j
@Component
public class LoginBruteForceGuard {

    /** 同一来源 IP + 同一用户名的失败阈值（达到即锁定）。 */
    @Value("${trunkline.security.login-bruteforce.max-failures:5}")
    private volatile int maxFailuresPerPrincipal = 5;

    /** 同一来源 IP 跨用户名的失败阈值（防「换用户名继续撞库」）。 */
    @Value("${trunkline.security.login-bruteforce.max-failures-per-ip:30}")
    private volatile int maxFailuresPerIp = 30;

    /** 失败计数窗口（分钟）：窗口之前的失败不计入。 */
    @Value("${trunkline.security.login-bruteforce.window-minutes:15}")
    private volatile int windowMinutes = 15;

    /** 达到阈值后的锁定时长（分钟）。 */
    @Value("${trunkline.security.login-bruteforce.lock-minutes:15}")
    private volatile int lockMinutes = 15;

    private static final long MINUTE_MS = 60_000L;
    private static final long SECOND_MS = 1_000L;
    private static final long CLEANUP_INTERVAL_MS = 5 * MINUTE_MS;
    private static final long RETENTION_MS = 60 * MINUTE_MS;
    private static final String PRINCIPAL_PREFIX = "principal:";
    private static final String IP_PREFIX = "ip:";
    private static final String KEY_SEPARATOR = "|";
    /** 本仓无 ErrorCode 枚举；字符串码 RATE_LIMITED_* 由 ApiException.resolveStatus 映射 429。 */
    private static final String RATE_LIMITED_LOGIN = "RATE_LIMITED_LOGIN";

    private final ExtendedSecurityAuditService auditService;

    private final Map<String, FailureState> states = new ConcurrentHashMap<>();

    private final AtomicLong lastCleanupMs = new AtomicLong(System.currentTimeMillis());

    public LoginBruteForceGuard(final ExtendedSecurityAuditService auditService) {
        this.auditService = auditService;
    }

    /** 当前生效参数快照。 */
    public LoginGuardSettings settings() {
        return new LoginGuardSettings(maxFailuresPerPrincipal, maxFailuresPerIp, windowMinutes, lockMinutes);
    }

    /**
     * 整体替换生效参数（热改入口）。不清计数：放宽阈值后被锁主体仍按旧锁到期时间解锁；
     * 想立刻恢复请调 {@link #unlock(String, String)}，两件事分开避免「改阈值」被误当「放行」。
     */
    public void applySettings(final LoginGuardSettings settings) {
        this.maxFailuresPerPrincipal = settings.maxFailuresPerPrincipal();
        this.maxFailuresPerIp = settings.maxFailuresPerIp();
        this.windowMinutes = settings.windowMinutes();
        this.lockMinutes = settings.lockMinutes();
    }

    /**
     * 检查该主体此刻是否仍锁定。未锁定返回空完成；锁定时以 429 {@link ApiException} 终止，
     * 文案带剩余等待时间。
     */
    public Mono<Void> checkNotLocked(final String username, final String clientIp) {
        final long now = System.currentTimeMillis();
        cleanupIfNeeded(now);
        final FailureState principalState = states.get(principalKey(username, clientIp));
        final FailureState ipState = states.get(ipKey(clientIp));
        final long lockedUntil = Math.max(lockedUntilOf(principalState), lockedUntilOf(ipState));
        if (lockedUntil > now) {
            final long remainingMs = lockedUntil - now;
            log.warn("登录请求被拒绝：仍在锁定窗口内, username={}, ip={}, 剩余 {} 秒",
                    username, clientIp, remainingMs / SECOND_MS);
            return Mono.error(ApiException.of(RATE_LIMITED_LOGIN,
                    "登录尝试过于频繁，请在 " + formatRemaining(remainingMs) + "后重试"));
        }
        return Mono.empty();
    }

    /** 记录一次登录失败；刚跨阈值时发 {@code BRUTE_FORCE_ATTEMPT} 审计并开始锁定。 */
    public void recordFailure(final String username, final String clientIp) {
        final long now = System.currentTimeMillis();
        if (crossedThreshold(principalKey(username, clientIp), maxFailuresPerPrincipal, now)) {
            auditBruteForce(username, clientIp, "account", maxFailuresPerPrincipal);
        }
        if (crossedThreshold(ipKey(clientIp), maxFailuresPerIp, now)) {
            auditBruteForce(username, clientIp, "ip", maxFailuresPerIp);
        }
    }

    /**
     * 登录成功：清零该 (IP, 用户名) 的失败计数。只清账号维度，不清 IP 维度 ——
     * 否则攻击者持一个有效账号即可用「失败若干次 + 成功一次」的节奏让 IP 计数一直归零。
     */
    public void recordSuccess(final String username, final String clientIp) {
        final FailureState state = states.get(principalKey(username, clientIp));
        if (state == null) {
            return;
        }
        synchronized (state) {
            state.failures.set(0);
            state.windowStartMs = System.currentTimeMillis();
        }
    }

    /**
     * 列出当前仍锁定的主体（按解锁时间升序）。只返回「正在被锁」的条目，
     * 计数未达阈值的不展示，避免控制台变成撞库观测台。
     */
    public List<LockedPrincipal> snapshotLocked() {
        final long now = System.currentTimeMillis();
        final List<LockedPrincipal> result = new ArrayList<>();
        states.forEach((key, state) -> {
            final long lockedUntil = state.lockedUntilMs;
            if (lockedUntil <= now) {
                return;
            }
            result.add(toLockedPrincipal(key, lockedUntil, (lockedUntil - now) / SECOND_MS));
        });
        result.sort(Comparator.comparingLong(LockedPrincipal::remainingSeconds));
        return result;
    }

    /**
     * 解除锁定并清空计数：两者都给只解该组合；只给用户名解该用户名所有 IP；
     * 只给 IP 解该 IP（含 IP 计数）；都不给等同 {@link #unlockAll()}。
     *
     * @return 实际清除的计数键数量
     */
    public int unlock(final String username, final String ip) {
        final boolean hasUser = username != null && !username.trim().isEmpty();
        final boolean hasIp = ip != null && !ip.trim().isEmpty();
        if (!hasUser && !hasIp) {
            return unlockAll();
        }
        if (hasUser && hasIp) {
            return states.remove(principalKey(username, ip)) != null ? 1 : 0;
        }
        final String ipKey = hasIp ? ipKey(ip) : null;
        final String suffix = hasUser ? KEY_SEPARATOR + normalize(username) : null;
        final List<String> targets = new ArrayList<>();
        states.keySet().forEach(key -> {
            if (ipKey != null && key.equals(ipKey)) {
                targets.add(key);
            } else if (suffix != null && key.startsWith(PRINCIPAL_PREFIX) && key.endsWith(suffix)) {
                targets.add(key);
            }
        });
        targets.forEach(states::remove);
        return targets.size();
    }

    /** 清空全部计数与锁定。 */
    public int unlockAll() {
        final int size = states.size();
        states.clear();
        return size;
    }

    private long lockedUntilOf(final FailureState state) {
        return state == null ? 0L : state.lockedUntilMs;
    }

    private boolean crossedThreshold(final String key, final int threshold, final long now) {
        final FailureState state = states.computeIfAbsent(key, k -> new FailureState(now));
        synchronized (state) {
            if (state.lockedUntilMs > now) {
                return false;
            }
            if (now - state.windowStartMs >= windowMs()) {
                state.windowStartMs = now;
                state.failures.set(0);
            }
            state.lastFailureMs = now;
            final int failures = state.failures.incrementAndGet();
            if (failures < threshold) {
                return false;
            }
            state.failures.set(0);
            state.windowStartMs = now;
            state.lockedUntilMs = now + lockMs();
            return true;
        }
    }

    private long windowMs() {
        return Math.max(0L, windowMinutes) * MINUTE_MS;
    }

    private long lockMs() {
        return Math.max(0L, lockMinutes) * MINUTE_MS;
    }

    private void auditBruteForce(final String username, final String clientIp,
            final String scope, final int threshold) {
        final String details = String.format(
                "登录失败次数达到阈值：scope=%s, threshold=%d, windowMinutes=%d, lockMinutes=%d",
                scope, threshold, windowMinutes, lockMinutes);
        log.warn("检测到登录暴力破解尝试: username={}, ip={}, {}", username, clientIp, details);
        try {
            auditService.auditSecurityEvent(AuditEventType.BRUTE_FORCE_ATTEMPT.name(), details, username, clientIp)
                    .onErrorResume(ex -> {
                        log.warn("记录暴力破解审计事件失败: {}", ex.getMessage());
                        return Mono.empty();
                    })
                    .subscribe();
        } catch (RuntimeException ex) {
            // 审计写入不得影响登录链：审计面异常只记日志
            log.warn("记录暴力破解审计事件失败: {}", ex.getMessage());
        }
    }

    private void cleanupIfNeeded(final long now) {
        final long last = lastCleanupMs.get();
        if (now - last < CLEANUP_INTERVAL_MS) {
            return;
        }
        if (!lastCleanupMs.compareAndSet(last, now)) {
            return;
        }
        final long cutoff = now - RETENTION_MS;
        states.entrySet().removeIf(entry -> entry.getValue().lastFailureMs < cutoff
                && entry.getValue().lockedUntilMs < cutoff);
        log.debug("清理过期的登录失败计数器，剩余: {}", states.size());
    }

    private static String principalKey(final String username, final String clientIp) {
        return PRINCIPAL_PREFIX + normalize(clientIp) + KEY_SEPARATOR + normalize(username);
    }

    private static String ipKey(final String clientIp) {
        return IP_PREFIX + normalize(clientIp);
    }

    /** 归一化：null 视为空串；用户名大小写不敏感（仅用于计数归组，与账号查找口径无关）。 */
    private static String normalize(final String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static LockedPrincipal toLockedPrincipal(final String key, final long lockedUntil, final long remaining) {
        if (key.startsWith(PRINCIPAL_PREFIX)) {
            final String rest = key.substring(PRINCIPAL_PREFIX.length());
            final int separator = rest.indexOf(KEY_SEPARATOR);
            final String ip = separator >= 0 ? rest.substring(0, separator) : rest;
            final String username = separator >= 0 ? rest.substring(separator + KEY_SEPARATOR.length()) : "";
            return new LockedPrincipal("account", username, ip, lockedUntil, remaining);
        }
        final String ip = key.startsWith(IP_PREFIX) ? key.substring(IP_PREFIX.length()) : key;
        return new LockedPrincipal("ip", "", ip, lockedUntil, remaining);
    }

    /** 剩余时间的人类可读形式（秒级；超过 1 分钟折成「N 分 M 秒」）。 */
    private static String formatRemaining(final long remainingMs) {
        final long seconds = Math.max(1L, (remainingMs + SECOND_MS - 1) / SECOND_MS);
        if (seconds < 60) {
            return seconds + " 秒";
        }
        return (seconds / 60) + " 分 " + (seconds % 60) + " 秒";
    }

    /**
     * 一条被锁主体的快照。
     *
     * @param scope 锁定维度：{@code account}（IP + 用户名）或 {@code ip}（仅 IP）
     */
    public record LockedPrincipal(String scope, String username, String ip,
            long lockedUntilEpochMs, long remainingSeconds) {
    }

    /** 单个计数键的窗口状态；锁与读都在 {@code synchronized(state)} 内进行。 */
    private static final class FailureState {
        private final AtomicInteger failures = new AtomicInteger(0);
        private volatile long windowStartMs;
        private volatile long lockedUntilMs;
        private volatile long lastFailureMs;

        private FailureState(final long now) {
            this.windowStartMs = now;
            this.lastFailureMs = now;
        }
    }
}
