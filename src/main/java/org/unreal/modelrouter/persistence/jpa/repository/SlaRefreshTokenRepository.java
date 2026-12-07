/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.unreal.modelrouter.persistence.jpa.entity.SlaRefreshTokenEntity;

import java.util.Optional;

/** SLA 刷新凭据仓库（P17）。 */
@Repository
public interface SlaRefreshTokenRepository extends JpaRepository<SlaRefreshTokenEntity, String> {

    Optional<SlaRefreshTokenEntity> findByTokenHash(String tokenHash);
}
