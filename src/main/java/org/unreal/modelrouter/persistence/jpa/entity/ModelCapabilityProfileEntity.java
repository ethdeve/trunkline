/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 模型能力画像实体（V19 建表，全局配置数据）。
 *
 * <p>画像按 canonical_id 全局唯一，无 tenant_id 列——由 {@code @TenantShared} 显式声明，
 * 避免 {@code TenantIsolationStartupGuard} 在多租户开态下 fail-fast。JSON 列以 TEXT 存储，
 * 反序列化在 Provider/Repository 适配层完成。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TenantShared(reason = "模型能力画像为全局配置，按 canonical_id 全局唯一")
@Entity
@Table(name = "model_capability_profile", indexes = {
        @Index(name = "idx_capability_profile_enabled", columnList = "enabled")})
public class ModelCapabilityProfileEntity {

    @Id
    @Column(name = "canonical_id", nullable = false)
    private String canonicalId;

    @Column(name = "model_id")
    private String modelId;

    @Column(name = "vendor")
    private String vendor;

    @Column(name = "service_type")
    private String serviceType;

    @Column(name = "aliases", columnDefinition = "TEXT")
    private String aliases;

    @Column(name = "strengths", columnDefinition = "TEXT")
    private String strengths;

    @Column(name = "use_cases", columnDefinition = "TEXT")
    private String useCases;

    @Column(name = "function_call")
    private String functionCall;

    @Column(name = "context_window")
    private String contextWindow;

    @Column(name = "multimodal")
    private String multimodal;

    @Column(name = "streaming")
    private Boolean streaming;

    @Column(name = "cost")
    private String cost;

    @Column(name = "latency")
    private String latency;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "source", nullable = false)
    private String source;

    @Column(name = "reason")
    private String reason;

    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
