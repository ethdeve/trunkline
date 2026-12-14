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
 * 一键虚拟模型场景模板实体（V19 建表，全局配置数据）。
 *
 * <p>模板按 id 全局唯一，无 tenant_id 列——由 {@code @TenantShared} 显式声明。
 * use_cases 列是 selection_json 内 useCases 的冗余索引列（PUT 时服务端派生回写），
 * selection/pool/rules 三段整段 JSON 存 TEXT。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TenantShared(reason = "场景模板为全局配置，按 id 全局唯一")
@Entity
@Table(name = "scenario_template", indexes = {
        @Index(name = "idx_scenario_template_enabled", columnList = "enabled")})
public class ScenarioTemplateEntity {

    @Id
    @Column(name = "id", nullable = false)
    private String id;

    @Column(name = "name")
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "use_cases", columnDefinition = "TEXT")
    private String useCases;

    @Column(name = "selection_json", columnDefinition = "TEXT")
    private String selectionJson;

    @Column(name = "pool_json", columnDefinition = "TEXT")
    private String poolJson;

    @Column(name = "rules_json", columnDefinition = "TEXT")
    private String rulesJson;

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
