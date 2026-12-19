/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceCatalogItemDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceUpsertRequest;
import org.unreal.modelrouter.common.controller.response.RouterResponse;

import java.security.Principal;
import java.util.List;

/**
 * OSS 厂商模型单价控制器（V21）：接管 {@code /api/config/prices} 契约。
 *
 * <p><b>路径/方法/DTO 完全对齐企业 {@code ModelPriceController} 与前端 {@code providerPrice.ts}</b>，
 * 前端零 DTO 改动。写权限仍由 OSS 侧 {@code FixedRoleAccessPolicy} 的 URL 规则裁决
 * （读 OPS / 写 ADMIN），本控制器不加方法级注解，避免两套口径。</p>
 *
 * <p><b>装配纪律</b>：走组件扫描 + 类级 {@code @ConditionalOnProperty(billing=false/matchIfMissing=true)}，
 * 与企业控制器 {@code ModelPriceController} 的 {@code billing=true} 严格互补，保证全容器只映射一个
 * {@code /api/config/prices/**}。精简上下文测试不扫描 {@code billing.price} 包，天然隔离、无需
 * {@code @ConditionalOnBean}（该注解在自动配置阶段早于组件扫描 bean 定义注册，曾导致生产漏注册）。</p>
 *
 * @author Trunkline Team
 */
@RestController
@RequestMapping("/api/config/prices")
@ConditionalOnProperty(prefix = "trunkline.license.feature", name = "billing",
        havingValue = "false", matchIfMissing = true)
@Tag(name = "厂商模型单价（OSS 基础价）", description = "接入管理「价格」tab 的 OSS 基础单价配置")
public final class OssModelPriceController {

    private final OssModelPriceService service;

    public OssModelPriceController(final OssModelPriceService service) {
        this.service = service;
    }

    /** 单价目录：一行 = 一个已接入的厂商模型（含 OSS 价表合并）。 */
    @GetMapping("/catalog")
    @Operation(summary = "查询单价目录", description = "已接入厂商模型 × OSS 基础价合并列表")
    public ResponseEntity<RouterResponse<List<OssModelPriceCatalogItemDTO>>> catalog() {
        return ResponseEntity.ok(RouterResponse.success(service.catalog()));
    }

    /** 全部单价行（含停用）。 */
    @GetMapping
    @Operation(summary = "查询单价列表", description = "返回全部 OSS 基础价行（含停用）")
    public ResponseEntity<RouterResponse<List<OssModelPriceDTO>>> list() {
        return ResponseEntity.ok(RouterResponse.success(service.listAll()));
    }

    /** 按模型名 upsert（ADMIN only，由 FixedRoleAccessPolicy 裁决）。 */
    @PutMapping("/{modelName}")
    @Operation(summary = "配置厂商模型单价", description = "按模型名写入输入/输出/缓存单价（¥/千 token）")
    public ResponseEntity<RouterResponse<OssModelPriceDTO>> upsert(
            @PathVariable final String modelName,
            @RequestBody final OssModelPriceUpsertRequest request,
            final Principal principal) {
        return ResponseEntity.ok(RouterResponse.success(
                service.upsert(modelName, request, operatorOf(principal)), "单价已保存"));
    }

    /** 删除单价行（ADMIN only）。 */
    @DeleteMapping("/{modelName}")
    @Operation(summary = "删除厂商模型单价", description = "删除后该模型回到未定价")
    public ResponseEntity<RouterResponse<Void>> delete(@PathVariable final String modelName,
                                                       final Principal principal) {
        service.delete(modelName, operatorOf(principal));
        return ResponseEntity.ok(RouterResponse.success(null, "单价已删除"));
    }

    /** 操作人只取服务端认证主体，不接受请求体自报；无主体记 system。 */
    private static String operatorOf(final Principal principal) {
        return principal != null && principal.getName() != null
                && !principal.getName().isBlank() ? principal.getName() : "system";
    }
}
