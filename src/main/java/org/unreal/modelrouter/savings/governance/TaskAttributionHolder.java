/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

/**
 * 任务归因上下文持有器（T0.1 / G1）。
 *
 * <p>参照 {@code enterprise/config/TenantContextHolder} 的静态入口惯例，用 ThreadLocal
 * 承载当前请求的 {@link TaskAttributionContext}。由入口 Filter 在同步段 set、
 * 在 finally 里 remove——<b>必须 remove</b>，否则线程池复用会把上一个请求的标签串到下一个请求。</p>
 *
 * <p><b>线程边界</b>：记账链路（{@code TokenUsageRecorder}）内部会 {@code publishOn(boundedElastic)}
 * 切线程，异步段读本 Holder 恒为 empty。调用方必须在同步段用 {@link #getOrEmpty()} 取快照、
 * 随 DTO 透传给异步段（见方案 T0.1 伪代码）。</p>
 *
 * <p>本类与开关解耦：Filter 在 {@code task-attribution.enabled=false} 时不 set，
 * 此处自然恒 empty，无需在读侧重复判断开关。</p>
 *
 * @author Trunkline Team
 */
public final class TaskAttributionHolder {

    private static final ThreadLocal<TaskAttributionContext> HOLDER = new ThreadLocal<>();

    private TaskAttributionHolder() {
    }

    /** 绑定当前线程的归因标签（null 等价于 remove）。 */
    public static void set(final TaskAttributionContext context) {
        if (context == null) {
            remove();
        } else {
            HOLDER.set(context);
        }
    }

    /** 读当前线程标签；无绑定或空标签返回 {@link TaskAttributionContext#empty()}。 */
    public static TaskAttributionContext getOrEmpty() {
        final TaskAttributionContext context = HOLDER.get();
        return context != null ? context : TaskAttributionContext.empty();
    }

    /** 当前线程是否绑定了非空标签。 */
    public static boolean hasAttribution() {
        final TaskAttributionContext context = HOLDER.get();
        return context != null && !context.isEmpty();
    }

    /**
     * 把当前标签写入审计 metadata map（追加式，不覆盖同名键）。
     *
     * <p>无标签时 no-op。供审计出口在<b>同步段</b>把标签并入
     * {@code SecurityAuditEvent.additionalData}，落 {@code security_audit.metadata} JSON 列
     * ——不改表结构、不动 V1 基线、不触企业 B1 哈希链字段顺序。</p>
     *
     * @param metadata 目标 map（由调用方提供，通常为 mutable HashMap）
     */
    public static void appendToMetadata(final java.util.Map<String, Object> metadata) {
        if (metadata == null) {
            return;
        }
        final TaskAttributionContext c = getOrEmpty();
        if (!c.isEmpty()) {
            putIfPresent(metadata, "taskId", c.taskId());
            putIfPresent(metadata, "businessLine", c.businessLine());
            putIfPresent(metadata, "feature", c.feature());
            putIfPresent(metadata, "costCenter", c.costCenter());
        }
    }

    private static void putIfPresent(final java.util.Map<String, Object> metadata,
                                     final String key, final String value) {
        if (value != null && !value.isBlank() && !metadata.containsKey(key)) {
            metadata.put(key, value);
        }
    }

    /** 清理当前线程标签——请求结束必须调用，防线程池复用串标签。 */
    public static void remove() {
        HOLDER.remove();
    }
}
