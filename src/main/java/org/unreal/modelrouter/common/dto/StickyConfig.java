/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.common.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话粘性配置 DTO（PUT 请求体，#1095/#1099 对齐）。
 *
 * <p>字段 {@code null} = 不修改；{@code enabled=false} = 显式关闭粘性。
 * 服务端缺省为「多实例时 tenant_model 开启」，未配置过的服务不输出 sticky 键。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class StickyConfig {

    /** 是否启用会话粘性（null=不修改） */
    private Boolean enabled;

    /** 亲和键作用域（null=不修改，服务端缺省 tenant_model） */
    private String affinityKeyScope;
}
