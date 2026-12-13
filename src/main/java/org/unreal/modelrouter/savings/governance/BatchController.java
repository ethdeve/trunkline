/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * H6 Batch 引导端点（T3.3）.
 *
 * <p>{@code POST /api/batch/submit} → 202 + TaskId；{@code GET /api/batch/{id}} → 任务状态。
 * 批量推理执行本身不在 OSS 落地（无推理通道），本端点只做"接受 + 跟踪"载体，
 * 真实批处理器由企业版/调用方按 TaskId 驱动。</p>
 *
 * @author Trunkline Team
 */
@RestController
@RequestMapping("/api/batch")
@Tag(name = "Batch 任务接口", description = "批量提交与任务状态查询")
public class BatchController {

    private final BatchSubmissionService submissionService;

    public BatchController(final BatchSubmissionService submissionService) {
        this.submissionService = submissionService;
    }

    /** 提交批次：单批 ≤20，202 接受 + TaskId。 */
    @PostMapping("/submit")
    @Operation(summary = "提交批处理任务", description = "单批 ≤20 条，返回 202 + TaskId")
    public Mono<ResponseEntity<RouterResponse<BatchSubmissionService.BatchTask>>> submit(
            @RequestBody final List<Object> items) {
        final BatchSubmissionService.Submission result = submissionService.submit(items, null);
        if (!result.accepted()) {
            return Mono.just(ResponseEntity.badRequest()
                    .body(RouterResponse.error(result.reason())));
        }
        return Mono.just(ResponseEntity.status(HttpStatus.ACCEPTED).body(RouterResponse.success(result.task())));
    }

    /** 查询任务状态。 */
    @GetMapping("/{taskId}")
    @Operation(summary = "查询批处理任务状态")
    public Mono<ResponseEntity<RouterResponse<BatchSubmissionService.BatchTask>>> status(
            @PathVariable final String taskId) {
        final BatchSubmissionService.BatchTask task = submissionService.get(taskId);
        if (task == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(RouterResponse.error("TASK_NOT_FOUND")));
        }
        return Mono.just(ResponseEntity.ok(RouterResponse.success(task)));
    }
}
