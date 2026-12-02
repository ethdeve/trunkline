package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * 实例熔断器配置实体
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TenantShared(reason = "实例级熔断运行时状态，以 instance_id 为唯一键，随实例而非租户归属")
@Entity
@Table(name = "instance_circuit_breaker")
public class InstanceCircuitBreakerEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "instance_id", nullable = false, unique = true)
    private Long instanceId;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = false;

    @Column(name = "failure_threshold")
    private Integer failureThreshold = 5;

    @Column(name = "timeout_ms")
    private Integer timeoutMs = 60000;

    @Column(name = "success_threshold")
    private Integer successThreshold = 2;

    /**
     * P19 V4 加列：跨副本版本线（同事务 +1），供 ClusterConfigSyncService 比较重载。
     */
    @Column(name = "version", nullable = false)
    @Builder.Default
    private Integer version = 0;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}