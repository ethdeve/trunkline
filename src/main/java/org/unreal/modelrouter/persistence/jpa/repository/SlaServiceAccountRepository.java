/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.unreal.modelrouter.persistence.jpa.entity.SlaServiceAccountEntity;

import java.util.Optional;

/** SLA 服务账号仓库（P17）。 */
@Repository
public interface SlaServiceAccountRepository extends JpaRepository<SlaServiceAccountEntity, String> {

    Optional<SlaServiceAccountEntity> findByName(String name);
}
