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
 * SLA 一次性接入令牌（P17）。
 *
 * <p>库里只存 SHA-256 摘要，明文只在签发时返回一次；默认 15 分钟有效、可绑来源 IP。
 * 一次性语义由仓储层的条件 UPDATE（used_at is null）兜住并发双花，不依赖实体乐观锁列。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@TenantShared(reason = "SLA 接入令牌是全局机器凭据，不按租户切分")
@Table(name = "sla_bootstrap_tokens")
public class SlaBootstrapTokenEntity {

    @Id
    @Column(name = "token_id", length = 64, nullable = false)
    private String tokenId;

    @Column(name = "account_id", length = 64, nullable = false)
    private String accountId;

    @Column(name = "token_hash", length = 128, nullable = false)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "used_at")
    private LocalDateTime usedAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    @Column(name = "allowed_ip", length = 64)
    private String allowedIp;

    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
