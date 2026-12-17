/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.unreal.modelrouter.persistence.jpa.entity.RuntimeConfigEntity;

import java.util.List;

/**
 * 运行时配置兜底仓库（V20）：表 {@code runtime_config}。
 *
 * <p>对外只经 {@code RuntimeConfigStore} 门面访问；本仓库只提供基础 CRUD 与前缀/批量删除
 * （供 clearOverrides 回滚点同步清 DB 行）。</p>
 *
 * @author Trunkline Team
 */
@Repository
public interface RuntimeConfigRepository extends JpaRepository<RuntimeConfigEntity, String> {

    /** 按完整键前缀删除（clearOverrides 回滚点：删除该域全部热改行）。 */
    void deleteByConfigKeyStartingWith(String prefix);

    /** 按完整键前缀查询（启动加载分域过滤）。 */
    List<RuntimeConfigEntity> findByConfigKeyStartingWith(String prefix);
}
