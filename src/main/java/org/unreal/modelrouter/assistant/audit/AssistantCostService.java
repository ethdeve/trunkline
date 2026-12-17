/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.audit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventQuery;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AI 助手成本聚合（方案 §5.2 环节④ / §5.4「写入侧跳过+助手侧核算」）。
 *
 * <p>助手系统 key 的消耗不写普通 {@code token_usage}（见 {@code TokenUsageRecorder}），
 * 成本从助手侧已有的审计记录聚合：按 5 个 {@code ASSISTANT_*} action + 时间范围拉
 * {@code findAuditEvents}，累加成功任务的 {@code metadata.tokens}，用当前模型的
 * {@link PriceResolver} 单价估算金额。</p>
 *
 * <p><b>诚实口径</b>：审计只记 token 总量、不含输入/输出拆分，金额按输入单价估算并标记
 * {@code estimated=true}；OSS 默认无价表（{@code CommunityPriceResolver} 恒空价）时
 * 金额记 {@code null}、{@code priced=false}，展示为「待定价」——未定价 ≠ ¥0（O2）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantCostService {

    private final ExtendedSecurityAuditService auditService;
    private final PriceResolver priceResolver;

    public AssistantCostService(final ExtendedSecurityAuditService auditService,
                                final PriceResolver priceResolver) {
        this.auditService = auditService;
        this.priceResolver = priceResolver;
    }

    /** 月度成本快照。 */
    public record CostSnapshot(long totalTokens, long taskCount, BigDecimal estimatedCostCny, boolean priced) {
    }

    /**
     * 聚合指定时间窗内助手消耗（成功任务）。
     *
     * @param from 起（含）
     * @param to   止（含）
     */
    public Mono<CostSnapshot> aggregate(final LocalDateTime from, final LocalDateTime to) {
        final AuditEventQuery query = new AuditEventQuery();
        query.setStartTime(from);
        query.setEndTime(to);
        query.setResourceId("assistant");
        query.setSuccess(true);

        return auditService.findAuditEvents(query)
                .collectList()
                .map(this::summarize)
                .onErrorResume(e -> {
                    log.warn("助手成本聚合失败，返回空快照: {}", e.toString());
                    return Mono.just(new CostSnapshot(0L, 0L, null, false));
                });
    }

    /** 本月（当前月 1 日 00:00 起）成本快照。 */
    public Mono<CostSnapshot> currentMonth() {
        final LocalDateTime now = LocalDateTime.now();
        final LocalDateTime from = now.withDayOfMonth(1).toLocalDate().atStartOfDay();
        return aggregate(from, now);
    }

    private CostSnapshot summarize(final List<AuditEvent> events) {
        long totalTokens = 0L;
        long taskCount = 0L;
        BigDecimal cost = BigDecimal.ZERO;
        boolean priced = true;
        for (final AuditEvent event : events) {
            final Map<String, Object> md = event.getMetadata();
            if (md == null) {
                continue;
            }
            final Object tokensVal = md.get("tokens");
            final Object outcome = md.get("outcome");
            // 只累加成功任务（审计 success 之外再按 outcome 兜一层，避免失败行残留 token=0 误计）。
            if (!AssistantAuditService.OUTCOME_SUCCESS.equals(String.valueOf(outcome))) {
                continue;
            }
            final long tokens = tokensVal instanceof Number n ? n.longValue() : 0L;
            if (tokens <= 0) {
                continue;
            }
            totalTokens += tokens;
            taskCount += 1;
            final String model = md.get("model") == null ? null : String.valueOf(md.get("model"));
            final Optional<PriceQuote> quote = model == null ? Optional.empty() : priceResolver.resolve(model);
            if (quote.isEmpty()) {
                priced = false;
                continue;
            }
            // 审计无输入/输出拆分：按输入单价估算（标记 estimated），与账单精确快照口径区分。
            final BigDecimal unit = quote.get().priceInput();
            if (unit == null) {
                priced = false;
                continue;
            }
            cost = cost.add(unit.multiply(BigDecimal.valueOf(tokens))
                    .divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP));
        }
        return new CostSnapshot(totalTokens, taskCount, priced ? cost : null, priced);
    }
}
