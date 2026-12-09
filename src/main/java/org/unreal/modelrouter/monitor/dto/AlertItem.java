/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 安全告警列表条目（v0.3.0 V0-1）。
 *
 * <p><b>白名单投影</b>：只暴露审计事件里的安全态势元数据，刻意不包含
 * 请求/响应正文、userId、明文 IP 与 tenantId。SLA 只读机器主体同样可见本字段集合，
 * 新增字段必须重新评审 SLA 可见面（见 v0.3.0 方案 §2.2 护栏 1）。</p>
 *
 * @author Trunkline Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AlertItem {

    /** 审计事件 ID（SECURITY_ALERT 的 eventId） */
    private String eventId;

    /** 告警类型（审计 action） */
    private String alertType;

    /** 告警标题 */
    private String title;

    /** 告警描述 */
    private String description;

    /** 级别：HIGH / MEDIUM / LOW / UNKNOWN */
    private String severity;

    /** 脱敏后的客户端 IP（仅掩码第三段） */
    private String clientIp;

    /** 触发阈值 */
    private String threshold;

    /** 告警时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @JsonDeserialize(using = LocalDateTimeDeserializer.class)
    @JsonSerialize(using = LocalDateTimeSerializer.class)
    private LocalDateTime timestamp;

    /** 处理状态；V0-1 固定 OPEN，V0-2 接入状态视图后替换 */
    private String status;

    /** 数据源，固定 SECURITY_ALERT */
    private String source;
}
