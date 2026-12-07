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
 * SLA 服务账号（P17，上游 3.9.1 issue #1174 移植）。
 *
 * <p>非人主体：不设密码，只能由一次性接入令牌换出的 refresh 凭据续期。
 * 社区版固定角色矩阵下只支持 {@code SLA_READONLY} 只读模板；管理端 API 暂不开放，
 * 账号由后续统一 API 写入本表。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@TenantShared(reason = "SLA 服务账号是全局机器身份，不按租户切分")
@Table(name = "sla_service_accounts")
public class SlaServiceAccountEntity {

    @Id
    @Column(name = "account_id", length = 64, nullable = false)
    private String accountId;

    @Column(name = "name", length = 64, nullable = false)
    private String name;

    @Column(name = "role_template", length = 32, nullable = false)
    private String roleTemplate;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;
}
