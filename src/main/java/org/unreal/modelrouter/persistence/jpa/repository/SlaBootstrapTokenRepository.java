/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.unreal.modelrouter.persistence.jpa.entity.SlaBootstrapTokenEntity;

import java.time.LocalDateTime;
import java.util.Optional;

/** SLA 一次性接入令牌仓库（P17）。 */
@Repository
public interface SlaBootstrapTokenRepository extends JpaRepository<SlaBootstrapTokenEntity, String> {

    Optional<SlaBootstrapTokenEntity> findByTokenHash(String tokenHash);

    /**
     * 条件标记已用：并发拿同一枚令牌时只有一个请求能把 used_at 从 null 改成 now。
     * 返回 0 表示已被其它请求消费，调用方按「令牌已被使用」拒绝。
     */
    @Modifying
    @Query("update SlaBootstrapTokenEntity t set t.usedAt = :usedAt "
            + "where t.tokenId = :tokenId and t.usedAt is null")
    int markUsed(@Param("tokenId") String tokenId, @Param("usedAt") LocalDateTime usedAt);
}
