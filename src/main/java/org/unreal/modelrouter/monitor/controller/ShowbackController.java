/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.savings.governance.ShowbackReport;
import org.unreal.modelrouter.savings.governance.ShowbackReportService;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;

/**
 * showback 成本分摊与账单可见性端点（T0.2 / G10）。
 *
 * <p>金额口径读 token_usage 成交价快照：社区版金额列恒 {@code PENDING_PRICING}，
 * 不显示 ¥0（未定价 ≠ ¥0）。失败请求单列 nonBillable 且不从总成本剔除。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@RestController
@RequestMapping("api/savings")
@Tag(name = "Showback", description = "成本分摊与账单可见性")
public class ShowbackController {

    private final ShowbackReportService reportService;

    public ShowbackController(final ShowbackReportService reportService) {
        this.reportService = reportService;
    }

    /**
     * 全局 showback 报表（按维度拆分 + unallocated 残差 + nonBillable 单列）。
     */
    @GetMapping("/showback")
    @Operation(summary = "showback 成本分摊", description = "按 team/product/customer/env/model/task 拆分的月度成本视图")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public Mono<RouterResponse<ShowbackReport>> showback(
            @RequestParam(value = "year", required = false) Integer year,
            @RequestParam(value = "month", required = false) Integer month,
            @RequestParam(value = "dimension", defaultValue = "model") String dimension) {
        final int[] ym = resolveYearMonth(year, month);
        final ShowbackReport.Dimension dim = parseDimension(dimension);
        return Mono.fromCallable(() -> reportService.aggregate(ym[0], ym[1], dim))
                .subscribeOn(Schedulers.boundedElastic())
                .map(vo -> RouterResponse.success(vo, "showback 报表成功"))
                .onErrorResume(e -> error("showback 报表失败", e));
    }

    /**
     * 我的账单视图（按当前登录用户过滤，personal 可见）。
     */
    @GetMapping("/bill/me")
    @Operation(summary = "我的账单", description = "当前登录用户按维度的成本视图")
    @PreAuthorize("hasAnyRole('USER','OPERATOR','ADMIN')")
    public Mono<RouterResponse<ShowbackReport>> myBill(
            final Authentication authentication,
            @RequestParam(value = "year", required = false) Integer year,
            @RequestParam(value = "month", required = false) Integer month,
            @RequestParam(value = "dimension", defaultValue = "task") String dimension) {
        final String owner = authentication != null ? authentication.getName() : null;
        final int[] ym = resolveYearMonth(year, month);
        final ShowbackReport.Dimension dim = parseDimension(dimension);
        return Mono.fromCallable(() -> reportService.aggregateForUser(owner, ym[0], ym[1], dim))
                .subscribeOn(Schedulers.boundedElastic())
                .map(vo -> RouterResponse.success(vo, "我的账单成功"))
                .onErrorResume(e -> error("我的账单失败", e));
    }

    /**
     * 部门账单视图（按业务线过滤，运维/管理员可见）。
     */
    @GetMapping("/bill/department")
    @Operation(summary = "部门账单", description = "指定部门（业务线）按维度的成本视图")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public Mono<RouterResponse<ShowbackReport>> departmentBill(
            @RequestParam(value = "department", required = false) String department,
            @RequestParam(value = "year", required = false) Integer year,
            @RequestParam(value = "month", required = false) Integer month,
            @RequestParam(value = "dimension", defaultValue = "task") String dimension) {
        final int[] ym = resolveYearMonth(year, month);
        final ShowbackReport.Dimension dim = parseDimension(dimension);
        return Mono.fromCallable(() -> reportService.aggregateForDepartment(department, ym[0], ym[1], dim))
                .subscribeOn(Schedulers.boundedElastic())
                .map(vo -> RouterResponse.success(vo, "部门账单成功"))
                .onErrorResume(e -> error("部门账单失败", e));
    }

    private static int[] resolveYearMonth(final Integer year, final Integer month) {
        final LocalDate today = LocalDate.now();
        final int effYear = year != null ? year : today.getYear();
        final int effMonth = month != null ? month : today.getMonthValue();
        if (effMonth < 1 || effMonth > 12) {
            throw ApiException.of("INVALID_PARAMETER", "month 必须在 1-12 之间");
        }
        return new int[]{effYear, effMonth};
    }

    private static ShowbackReport.Dimension parseDimension(final String raw) {
        if (raw == null || raw.isBlank()) {
            return ShowbackReport.Dimension.MODEL;
        }
        try {
            return ShowbackReport.Dimension.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.of("INVALID_PARAMETER", "dimension 非法: " + raw);
        }
    }

    private static Mono<RouterResponse<ShowbackReport>> error(final String msg, final Throwable e) {
        log.error("{}: {}", msg, e.toString());
        return Mono.error(ApiException.of("INTERNAL_ERROR", msg));
    }
}
