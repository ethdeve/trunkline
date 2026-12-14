/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import org.unreal.modelrouter.router.scenario.ScenarioApplyResult;
import org.unreal.modelrouter.router.scenario.ScenarioTemplateAdminService;
import org.unreal.modelrouter.router.scenario.ScenarioTemplateService;
import org.unreal.modelrouter.router.scenario.TemplateAdminView;
import org.unreal.modelrouter.router.scenario.TemplateUpsertRequest;

import java.util.List;
import java.util.Map;

/**
 * 一键虚拟模型场景模板端点（v0.2.0）。
 *
 * <p>沿用同步 {@code ResponseEntity<RouterResponse<...>>} 风格，未加方法级
 * {@code @PreAuthorize}，授权交给 URL 固定角色矩阵（OPS）——与画像 Controller 同构。</p>
 *
 * @author Trunkline Team
 */
@RestController
@RequestMapping("/api/config/scenarios")
@CrossOrigin(origins = "*")
@Tag(name = "一键虚拟模型", description = "按用途选模并一键建池 + 路由规则（v0.2.0）")
public class ScenarioTemplateController {

    private final ScenarioTemplateService service;
    private final ScenarioTemplateAdminService adminService;

    public ScenarioTemplateController(final ScenarioTemplateService service,
                                      final ScenarioTemplateAdminService adminService) {
        this.service = service;
        this.adminService = adminService;
    }

    @GetMapping
    @Operation(summary = "场景模板列表", description = "返回 DB 全量模板（含 source/version/enabled）；JSON 加字段向后兼容")
    public ResponseEntity<RouterResponse<List<TemplateAdminView>>> list() {
        return ResponseEntity.ok(RouterResponse.success(adminService.listAllForAdmin()));
    }

    @PostMapping("/preview")
    @Operation(summary = "预览场景", description = "只生成将创建的池与规则草稿，不落库（body: {scenarioId}）")
    public ResponseEntity<RouterResponse<ScenarioApplyResult>> preview(
            @RequestBody(required = false) final Map<String, Object> body) {
        final Object id = body == null ? null : body.get("scenarioId");
        return ResponseEntity.ok(RouterResponse.success(service.preview(id == null ? null : id.toString())));
    }

    @PostMapping("/{id}/apply")
    @Operation(summary = "一键应用场景", description = "按画像选模，创建池与规则并热生效，返回已创建项摘要")
    public ResponseEntity<RouterResponse<ScenarioApplyResult>> apply(@PathVariable("id") final String id) {
        return ResponseEntity.ok(RouterResponse.success(service.apply(id)));
    }

    // ============ v2.1 模板库动态更新（新增 4 端点；禁止 @PreAuthorize） ============

    @PutMapping
    @Operation(summary = "新增或整条更新模板", description = "version 乐观锁；冲突 409；source 服务端裁决")
    public ResponseEntity<RouterResponse<TemplateAdminView>> saveTemplate(
            @RequestBody final TemplateUpsertRequest request,
            @RequestHeader(value = "X-Operator", required = false) final String operator) {
        return ResponseEntity.ok(RouterResponse.success(adminService.save(request, operator)));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "软删除模板", description = "enabled=false，reason 必填")
    public ResponseEntity<RouterResponse<Void>> deleteTemplate(
            @PathVariable("id") final String id,
            @RequestParam("reason") final String reason,
            @RequestHeader(value = "X-Operator", required = false) final String operator) {
        adminService.delete(id, reason, operator);
        return ResponseEntity.ok(RouterResponse.success(null));
    }

    @PostMapping("/sync")
    @Operation(summary = "内置模板幂等补种", description = "只补缺失 id，不覆盖现场数据")
    public ResponseEntity<RouterResponse<Map<String, Object>>> syncTemplates() {
        return ResponseEntity.ok(RouterResponse.success(Map.of("added", adminService.syncBuiltin())));
    }

    @PostMapping("/refresh")
    @Operation(summary = "刷新模板缓存", description = "清本副本快照后重读 DB")
    public ResponseEntity<RouterResponse<Map<String, Object>>> refreshTemplates() {
        return ResponseEntity.ok(RouterResponse.success(adminService.refresh()));
    }
}
