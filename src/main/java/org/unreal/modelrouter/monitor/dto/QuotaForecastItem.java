/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 配额触顶预测单条读数（v0.3.0「看得更清」V0-3）。
 *
 * <p>每个窗口最多产两条 item：{@code REQUESTS}（请求数上限）与 {@code TOKENS}
 * （token 上限，{@code MINUTE} 窗口不产——既有 {@code rateLimitPerMinute} 无 token 对应项）。</p>
 *
 * <p><b>口径</b>：{@code burnRatePerMinute} 是<b>本窗口累计均值</b>（已用量 ÷ 窗口已流逝分钟数），
 * 不是滑动瞬时速率；{@code exhaustedAt} 只在本自然窗口内预测，跨窗口一律 {@code null}
 * （理由见 {@code reason}），不外推到下一窗口。</p>
 *
 * <p><b>字段冻结护栏（S1 拍板）</b>：本 DTO 走 OPS 监控面，字段集合变更需重新评审
 * SLA 只读可见面；禁止加入请求 / 响应正文、userId、明文 IP、tenantId。</p>
 *
 * @param dimension        固定 {@code API_KEY}（本版只做 Key 维度，组织维放 0.3.x）
 * @param apiKeyId         API Key ID
 * @param window           窗口类型（MINUTE / HOUR / DAY / MONTH）
 * @param metric           预测指标（{@code REQUESTS} | {@code TOKENS}）
 * @param requestLimit     该窗口请求数上限（{@code <= 0} 表示不限）
 * @param tokenLimit       该窗口 token 上限（{@code <= 0} 表示不限；MINUTE 恒 0）
 * @param used             本窗口已用量（与 {@code metric} 对应）
 * @param remaining        剩余额度（不限时 {@code -1}）
 * @param burnRatePerMinute 本窗口累计均值 / 分钟
 * @param exhaustedAt      预计耗尽时间；{@code null} = 本窗口不会耗尽 / 样本不足 / 不限
 * @param confidence       置信度（HIGH / MEDIUM / LOW，阈值见 QuotaForecastService）
 * @param reason           边界说明；正常预测为 {@code null}，取值见 QuotaForecastService 常量
 * @param cost             本 Key 本窗口已定价用量的快照金额（¥，字符串）；null=无可计价用量
 *                         （平台总览费用视图「已用金额」，与 Token 视图同窗口；未定价≠¥0）
 * @author Trunkline Team
 * @modified Trunkline Team
 */
public record QuotaForecastItem(
        String dimension,
        String apiKeyId,
        String window,
        String metric,
        long requestLimit,
        long tokenLimit,
        long used,
        long remaining,
        double burnRatePerMinute,
        @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime exhaustedAt,
        String confidence,
        String reason,
        String cost) {

    /** 兼容构造器（旧 12 参数签名，cost=null）：既有告警调度测试/调用方零改动。 */
    public QuotaForecastItem(String dimension, String apiKeyId, String window, String metric,
                             long requestLimit, long tokenLimit, long used, long remaining,
                             double burnRatePerMinute, LocalDateTime exhaustedAt,
                             String confidence, String reason) {
        this(dimension, apiKeyId, window, metric, requestLimit, tokenLimit, used, remaining,
                burnRatePerMinute, exhaustedAt, confidence, reason, null);
    }
}
