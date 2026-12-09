/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 安全告警列表响应（v0.3.0 V0-1）。
 *
 * <p>本版采用「有上限抓取 + 内存过滤 + 客户端分页」：{@code totalElements} 是
 * cap 内过滤后的条数，不是数据库精确总数；{@code truncated=true} 时前端必须提示
 * 缩小时间窗。禁止把未过滤的 count 当总数。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AlertListResponse {

    /** 当前客户端页 */
    private List<AlertItem> items;

    /** cap 内过滤后的精确条数 */
    private long totalElements;

    /** 实际扫描的审计事件条数 */
    private int scanned;

    /** 扫描是否触顶（仍可能有更早记录） */
    private boolean truncated;

    /** 客户端页号，从 0 开始 */
    private int page;

    /** 每页条数 */
    private int size;
}
