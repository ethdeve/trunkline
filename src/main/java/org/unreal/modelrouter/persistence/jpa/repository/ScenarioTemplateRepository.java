/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.unreal.modelrouter.persistence.jpa.entity.ScenarioTemplateEntity;

import java.util.List;
import java.util.Optional;

/**
 * 场景模板 Repository（V19 表）。
 *
 * @author Trunkline Team
 */
public interface ScenarioTemplateRepository extends JpaRepository<ScenarioTemplateEntity, String> {

    /** 运行期模板：只读启用行。 */
    List<ScenarioTemplateEntity> findAllByEnabledTrue();

    /** 管理端：全部行（含软删）。 */
    List<ScenarioTemplateEntity> findAllByOrderByIdAsc();

    Optional<ScenarioTemplateEntity> findByIdIgnoreCase(String id);
}
