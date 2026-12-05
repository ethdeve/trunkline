/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.unreal.modelrouter.persistence.jpa.entity.LoginGuardConfigEntity;

/**
 * 登录保护配置仓库（P14）：单行表 {@code security_login_guard_config}。
 */
@Repository
public interface LoginGuardConfigRepository extends JpaRepository<LoginGuardConfigEntity, String> {
}
