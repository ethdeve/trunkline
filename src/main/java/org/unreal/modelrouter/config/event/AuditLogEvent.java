package org.unreal.modelrouter.config.event;

import java.time.Instant;
import java.util.Map;

/**
 * 审计日志事件（P9-3，上游 3.8.8 #1166 思路借鉴）。
 *
 * <p>用于异步记录控制台写操作审计。事件只携带 method/path/status/duration_ms/traceId，
 * 刻意不带请求体——控制台写接口的 body 可能含 API Key 等敏感字段。</p>
 *
 * @author Trunkline Team
 */
public record AuditLogEvent(
        /** 可读操作名，如 config.instance.update */
        String operation,

        /** 实体类型：SERVICE_CONFIG / INSTANCE / TRACE_CONFIG / VERSION */
        String entityType,

        /** 实体标识（服务类型或归一化后的路径） */
        String entityId,

        /** 审计明细（不含 body） */
        Map<String, Object> data,

        /** 操作人 */
        String userId,

        /** 事件发生时间 */
        Instant timestamp) {

    public static AuditLogEvent serviceConfig(
            final String operation,
            final String serviceType,
            final Map<String, Object> data,
            final String userId) {
        return new AuditLogEvent(operation, "SERVICE_CONFIG", serviceType, data, userId, Instant.now());
    }

    public static AuditLogEvent instance(
            final String operation,
            final String instanceId,
            final Map<String, Object> data,
            final String userId) {
        return new AuditLogEvent(operation, "INSTANCE", instanceId, data, userId, Instant.now());
    }

    public static AuditLogEvent version(
            final String operation,
            final int versionNumber,
            final Map<String, Object> data,
            final String userId) {
        return new AuditLogEvent(operation, "VERSION", String.valueOf(versionNumber), data, userId, Instant.now());
    }

    public static AuditLogEvent traceConfig(
            final String operation,
            final Map<String, Object> data,
            final String userId) {
        return new AuditLogEvent(operation, "TRACE_CONFIG", "default", data, userId, Instant.now());
    }
}
