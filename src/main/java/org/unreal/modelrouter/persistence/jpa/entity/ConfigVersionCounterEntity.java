package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P19 版本计数器实体（V4 迁移建表）。
 *
 * <p>值对象用途：让 Hibernate 由实体建出的 schema 与 Flyway 迁移结果保持一致
 * （{@code H2BaselineMatchesEntityModelTest} 的逐项对比契约）；写入仍走
 * {@code ConfigVersionAllocator} 的 JdbcTemplate 行锁原子递增，不走 JPA。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TenantShared(reason = "版本计数器是全局配置元数据，与租户无关（共享同一递增序列）")
@Entity
@Table(name = "config_version_counter")
public class ConfigVersionCounterEntity {

    @Id
    @Column(name = "config_key", nullable = false)
    private String configKey;

    @Column(name = "last_version", nullable = false)
    private Long lastVersion;
}
