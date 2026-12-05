/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.ratelimit;

/**
 * 登录保护（暴力破解频控）的生效参数快照（P14，上游 3.9.1 issue #1176 移植）。
 *
 * <p>来源两层：启动时 {@code @Value} 从配置读到默认值，随后 {@link LoginGuardConfigService}
 * 用数据库那一行整体覆盖；热改时由服务层调
 * {@link LoginBruteForceGuard#applySettings(LoginGuardSettings)} 一次换掉，避免读到
 * 「一半新一半旧」的组合。</p>
 *
 * @param maxFailuresPerPrincipal 同一 IP + 同一用户名的失败阈值（≥ 1）
 * @param maxFailuresPerIp        同一 IP 跨用户名的失败阈值（≥ 1）
 * @param windowMinutes           失败计数窗口（分钟，≥ 0；0 表示不累计）
 * @param lockMinutes             达到阈值后的锁定时长（分钟，≥ 0；0 表示只记录不锁定）
 */
public record LoginGuardSettings(
        int maxFailuresPerPrincipal,
        int maxFailuresPerIp,
        int windowMinutes,
        int lockMinutes) {

    /**
     * 构造并校验。阈值必须 ≥ 1（0 会让第一次失败就永久锁定，语义上等于拒绝一切登录）；
     * 窗口与锁定时长允许 0，分别表示「不累计」与「只记录不锁定」。
     */
    public LoginGuardSettings {
        if (maxFailuresPerPrincipal < 1) {
            throw new IllegalArgumentException("maxFailuresPerPrincipal 必须 ≥ 1: " + maxFailuresPerPrincipal);
        }
        if (maxFailuresPerIp < 1) {
            throw new IllegalArgumentException("maxFailuresPerIp 必须 ≥ 1: " + maxFailuresPerIp);
        }
        if (windowMinutes < 0) {
            throw new IllegalArgumentException("windowMinutes 不能为负: " + windowMinutes);
        }
        if (lockMinutes < 0) {
            throw new IllegalArgumentException("lockMinutes 不能为负: " + lockMinutes);
        }
    }
}
