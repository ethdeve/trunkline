package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 异常链路归档实体（P9-4）。
 *
 * <p>只存失败链路的 7 天排障快照。{@code spans_json} 保存完整 span 列表供事后还原；
 * {@code created_at} 是清理依据。该表**不承担**企业 archive/WORM、哈希链或合规举证职责，
 * 因此没有哈希、签名、留存策略等字段。</p>
 *
 * @author Trunkline Team
 */
@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TenantShared(reason = "异常链路排障归档，属全局运维数据，不按租户切分")
@Table(name = "trace_archive",
       indexes = @Index(name = "idx_trace_archive_created_at", columnList = "created_at"))
public class TraceArchiveEntity {

    @Id
    @Column(name = "trace_id", length = 64, nullable = false)
    private String traceId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "service", length = 64)
    private String service;

    @Column(name = "operation", length = 255)
    private String operation;

    @Column(name = "duration_ms")
    private Double durationMs;

    @Column(name = "status_code", length = 16)
    private String statusCode;

    @Column(name = "error_count", nullable = false)
    private Integer errorCount;

    @Column(name = "spans_json", nullable = false, columnDefinition = "TEXT")
    private String spansJson;
}
