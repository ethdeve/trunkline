/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 运行时配置 DB 兜底行（V20）。
 *
 * <p>只存「热改过的值」——不做全量默认值 seed，避免日后调整代码默认值被 DB 旧行遮蔽
 * （方案 D2）。两类行共用本表：</p>
 * <ul>
 *   <li>逐键行：{@code config_key = trunkline.assistant.*} / {@code trunkline.savings.*}，
 *       {@code config_value} 为标量字符串；单键回滚 = 删行。</li>
 *   <li>域快照行：{@code config_key = quota.hot} / {@code response-cache.hot}，
 *       {@code config_value} 为部分更新合并后的 JSON 快照。</li>
 * </ul>
 *
 * <p>本表是服务级运维旋钮，不按租户切分；写入键由 {@code RuntimeConfigStore} 白名单守卫，
 * 保证无密钥/令牌落库。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@TenantShared(reason = "运行时配置兜底全局表（assistant/savings 逐键 + quota/response-cache 域快照），服务级热改旋钮，不按租户切分")
@Table(name = "runtime_config")
public class RuntimeConfigEntity {

    /** 完整键名或域名（主键）。 */
    @Id
    @Column(name = "config_key", length = 128, nullable = false)
    private String configKey;

    /** 标量字符串或 JSON 快照。 */
    @Column(name = "config_value", length = 4000, nullable = false)
    private String configValue;

    /** 最后一次修改者（控制台用户名；可为空）。 */
    @Column(name = "updated_by", length = 64)
    private String updatedBy;

    /** 最后一次修改时间。 */
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
