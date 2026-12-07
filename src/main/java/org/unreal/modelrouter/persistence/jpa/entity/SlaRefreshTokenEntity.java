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
 * SLA 长期刷新凭据（P17）。
 *
 * <p>只存 SHA-256 摘要；滚动续期有 90 天窗口，但 {@code absoluteExpiresAt} 给出 365 天绝对上限，
 * 防止「一直在用 = 永不过期」。吊销即写 {@code revokedAt}，凭据立即失效。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@TenantShared(reason = "SLA 刷新凭据是全局机器凭据，不按租户切分")
@Table(name = "sla_refresh_tokens")
public class SlaRefreshTokenEntity {

    @Id
    @Column(name = "token_id", length = 64, nullable = false)
    private String tokenId;

    @Column(name = "account_id", length = 64, nullable = false)
    private String accountId;

    @Column(name = "token_hash", length = 128, nullable = false)
    private String tokenHash;

    @Column(name = "issued_at", nullable = false)
    private LocalDateTime issuedAt;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "absolute_expires_at")
    private LocalDateTime absoluteExpiresAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    @Column(name = "last_used_at")
    private LocalDateTime lastUsedAt;

    @Column(name = "client_ip", length = 64)
    private String clientIp;
}
