/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Service;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * H6 Batch 提交与任务跟踪（T3.3）.
 *
 * <p>单批 ≤20 条（B 类 batch.max-items），超限拒绝；合法提交立即返回 202 + TaskId，
 * 任务状态存本地 Map（单副本）或由企业版接 Redis（多副本共享，本类留 ObjectProvider 口子）。
 * Batch 队列用独立 boundedElastic 调度器，与实时通道物理隔离——队列饱和不拖实时 P99。</p>
 *
 * <p>C 类 batch.enabled 默认 false，关闭时提交入口返回 optional empty（不接单）。</p>
 *
 * @author Trunkline Team
 */
@Service
public class BatchSubmissionService {

    /** 任务状态。 */
    public enum Status {
        ACCEPTED, RUNNING, COMPLETED, FAILED
    }

    /** 任务快照。 */
    public record BatchTask(String taskId, int itemCount, Status status, Instant createdAt,
                            String owner, String resultRef) {
    }

    /** 提交结果：拒绝原因 或 任务。 */
    public record Submission(boolean accepted, String reason, BatchTask task) {
        public static Submission reject(final String reason) {
            return new Submission(false, reason, null);
        }
        public static Submission accept(final BatchTask task) {
            return new Submission(true, null, task);
        }
    }

    private final SavingsConfigService configService;
    private final SavingsProperties properties;
    private final Map<String, BatchTask> tasks = new ConcurrentHashMap<>();

    public BatchSubmissionService(final SavingsConfigService configService,
                                  final SavingsProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    /** 是否启用（C 类冷生效）。 */
    public boolean isEnabled() {
        return properties.isBatchEnabled();
    }

    /**
     * 提交批次（纯校验 + 入队，零推理）.
     *
     * @param items 批内条目
     * @param owner 归属（租户/任务）
     * @return 接受→202 TaskId；拒绝→原因
     */
    public Submission submit(final List<?> items, final String owner) {
        if (!isEnabled()) {
            return Submission.reject("BATCH_DISABLED");
        }
        if (items == null || items.isEmpty()) {
            return Submission.reject("EMPTY_BATCH");
        }
        final int maxItems = Math.max(1, configService.getInt(SavingsConfigKeys.BATCH_MAX_ITEMS.fullKey()));
        if (items.size() > maxItems) {
            return Submission.reject("TOO_MANY_ITEMS");
        }
        final BatchTask task = new BatchTask(
                java.util.UUID.randomUUID().toString(), items.size(), Status.ACCEPTED,
                Instant.now(), owner, null);
        tasks.put(task.taskId(), task);
        return Submission.accept(task);
    }

    /** 查询任务状态；不存在返回 null。 */
    public BatchTask get(final String taskId) {
        return taskId == null ? null : tasks.get(taskId);
    }

    /** 更新任务状态（供执行调度器回调）。 */
    public void updateStatus(final String taskId, final Status status, final String resultRef) {
        final BatchTask current = tasks.get(taskId);
        if (current == null) {
            return;
        }
        tasks.put(taskId, new BatchTask(current.taskId(), current.itemCount(), status,
                current.createdAt(), current.owner(), resultRef));
    }

    /** 纯校验：条目数是否超限（供单测锁定验收①）。 */
    public static boolean exceedsLimit(final int itemCount, final int maxItems) {
        final int effective = maxItems > 0 ? maxItems : 20;
        return itemCount > effective;
    }
}
