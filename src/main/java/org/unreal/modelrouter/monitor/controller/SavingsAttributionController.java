/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.savings.governance.SavingsAttributionReport;
import org.unreal.modelrouter.savings.governance.SavingsAttributionReportService;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;

/**
 * S8 省钱归因端点（T4.10）——与 showback 的「花了多少」并列，不混算.
 *
 * <p>金额读账本已固化的 {@code saved_amount}；未定价行单列 pendingRequests，
 * 展示串统一为「待定价」，社区版不会显示 ¥0。</p>
 *
 * @author Trunkline Team
 */
@RestController
@RequestMapping("api/savings")
@Tag(name = "Savings Attribution", description = "省钱归因（节省额，与成本分摊并列）")
public class SavingsAttributionController {

    private final SavingsAttributionReportService reportService;

    public SavingsAttributionController(final SavingsAttributionReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping("/attribution")
    @Operation(summary = "省钱归因报表", description = "按自然月汇总节省次数、节省金额与待定价笔数")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public Mono<RouterResponse<SavingsAttributionReport>> attribution(
            @RequestParam(value = "year", required = false) Integer year,
            @RequestParam(value = "month", required = false) Integer month) {
        final LocalDate today = LocalDate.now();
        final int effYear = year != null ? year : today.getYear();
        final int effMonth = month != null ? month : today.getMonthValue();
        if (effMonth < 1 || effMonth > 12) {
            return Mono.error(ApiException.of("INVALID_PARAMETER", "month 必须在 1-12 之间"));
        }
        return Mono.fromCallable(() -> reportService.aggregate(effYear, effMonth))
                .subscribeOn(Schedulers.boundedElastic())
                .map(vo -> RouterResponse.success(vo, "省钱归因报表成功"))
                .onErrorResume(e -> Mono.error(ApiException.of("INTERNAL_ERROR", "省钱归因报表失败")));
    }
}
