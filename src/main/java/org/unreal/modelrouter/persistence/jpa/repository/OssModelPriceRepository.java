/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.unreal.modelrouter.persistence.jpa.entity.OssModelPriceEntity;

/**
 * OSS 基础价表仓库（V21）：表 {@code oss_model_price}。
 *
 * <p>对外只经 {@code OssModelPriceStore} 门面访问；只读缓存与 fail-soft 在门面实现。</p>
 *
 * @author Trunkline Team
 */
@Repository
public interface OssModelPriceRepository extends JpaRepository<OssModelPriceEntity, String> {

    /** 是否存在启用且两主价齐全的行（hasAnyPrice 门禁，避免全表加载）。 */
    boolean existsByEnabledTrueAndPriceInputNotNullAndPriceOutputNotNull();
}
