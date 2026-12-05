/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 登录保护（暴力破解频控）的持久化配置（P14，上游 3.9.1 issue #1176 移植）。
 *
 * <p>为什么落库：这几个阈值是线上出了状况要立刻调的旋钮 —— 误把管理员锁在门外时，
 * 运维要先把锁定时长压到 1 分钟，而不是改配置再重启。口径与 {@code jwt_accounts} 一致：
 * <b>YAML 只提供首次初始值，落库之后以数据库为准</b>。</p>
 *
 * <p>表固定只有一行（{@link #DEFAULT_ID}）：四项永远整体读写，单行避免键值表的半配置中间态。
 * 本表存「规则」，{@link LoginBruteForceGuard} 的内存计数存「状态」——重启只清计数，不丢阈值。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@TenantShared(reason = "登录保护全局单行配置表（DEFAULT_ID=default），服务级运维旋钮，不按租户切分")
@Table(name = "security_login_guard_config")
public class LoginGuardConfigEntity {

    /** 单行配置的固定主键。 */
    public static final String DEFAULT_ID = "default";

    @Id
    @Column(name = "config_id", length = 32, nullable = false)
    private String configId;

    /** 同一来源 IP + 同一用户名的失败阈值。 */
    @Column(name = "max_failures_per_principal", nullable = false)
    private Integer maxFailuresPerPrincipal;

    /** 同一来源 IP 跨用户名的失败阈值。 */
    @Column(name = "max_failures_per_ip", nullable = false)
    private Integer maxFailuresPerIp;

    /** 失败计数窗口（分钟）。 */
    @Column(name = "window_minutes", nullable = false)
    private Integer windowMinutes;

    /** 达到阈值后的锁定时长（分钟）。 */
    @Column(name = "lock_minutes", nullable = false)
    private Integer lockMinutes;

    /** 最后一次修改者（控制台用户名；启动期自动初始化为 system）。 */
    @Column(name = "updated_by", length = 64)
    private String updatedBy;

    /** 最后一次修改时间。 */
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
