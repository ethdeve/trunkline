/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.unreal.modelrouter.persistence.jpa.entity.ModelCapabilityProfileEntity;

import java.util.List;
import java.util.Optional;

/**
 * 画像库 Repository（V19 表）。
 *
 * @author Trunkline Team
 */
public interface ModelCapabilityProfileRepository
        extends JpaRepository<ModelCapabilityProfileEntity, String> {

    /** 运行时画像：只读启用行（软删行仅供管理端审计追溯）。 */
    List<ModelCapabilityProfileEntity> findAllByEnabledTrue();

    /** 管理端：全部行（含软删）。 */
    List<ModelCapabilityProfileEntity> findAllByOrderByCanonicalIdAsc();

    Optional<ModelCapabilityProfileEntity> findByCanonicalId(String canonicalId);
}
