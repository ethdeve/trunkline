/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.quota;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.quota.QuotaDimension;
import org.unreal.modelrouter.auth.security.quota.QuotaEnforcementService;
import org.unreal.modelrouter.auth.security.quota.QuotaLedgerService;
import org.unreal.modelrouter.auth.security.quota.QuotaLimitSet;
import org.unreal.modelrouter.auth.security.quota.QuotaUsage;
import org.unreal.modelrouter.auth.security.quota.QuotaWindow;
import org.unreal.modelrouter.monitor.dto.QuotaForecastItem;
import org.unreal.modelrouter.monitor.dto.QuotaForecastResponse;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 配额触顶预测服务（v0.3.0「看得更清」V0-3，只读）。
 *
 * <p>按 API Key 维度、指定窗口，用<b>本窗口累计均值</b>估算额度耗尽时间。全程只读：
 * 不写账本、不触发判定、不改限额。</p>
 *
 * <p><b>口径边界（诚实边界，见实施方案 §9）</b>：</p>
 * <ul>
 *   <li>预测基于窗口累计均值（已用量 ÷ 已流逝分钟），不是滑动瞬时速率；</li>
 *   <li>只在本自然窗口内预测：{@code exhaustedAt} 钳到窗口终点，跨窗口不外推
 *       （账本是自然时间对齐窗口，下一窗口用量与速率无关）；</li>
 *   <li>{@link QuotaLedgerService#usage} 返回 empty 同时覆盖「确实零用量」与「读失败降级」，
 *       本版统一显示 {@code NO_USAGE}，不冒充精确读数；</li>
 *   <li>账本未启用（{@code trunkline.quota.enabled=false}）返回 {@code LEDGER_DISABLED}，
 *       不抛异常。</li>
 * </ul>
 *
 * <p><b>阻塞读隔离</b>：{@code usage()} 是同步阻塞读（本地 / Redis / DB），与
 * {@code QuotaMonitoringController} usage 端点（issue #105）同口径，整体切到
 * {@link Schedulers#boundedElastic()}，不阻塞事件循环。</p>
 *
 * @author Trunkline Team
 * @modified Trunkline Team
 */
@Slf4j
@Service
public class QuotaForecastService {

    /** 顶层 reason：账本未启用（trunkline.quota.enabled=false）。 */
    public static final String REASON_LEDGER_DISABLED = "LEDGER_DISABLED";

    /** 顶层 reason：API Key 不存在（索引缺失 / 读取异常），与「Key 存在但不限额」严格区分。 */
    public static final String REASON_API_KEY_NOT_FOUND = "API_KEY_NOT_FOUND";

    /** 顶层 reason：当前窗口无账本行（零用量或读失败降级，统一口径）。 */
    public static final String REASON_NO_USAGE = "NO_USAGE";

    /** item reason：限额 {@code <= 0}（不限），remaining = -1、不预测耗尽时间。 */
    public static final String ITEM_REASON_UNLIMITED = "UNLIMITED";

    /** item reason：本窗口已用满（remaining = 0），已耗尽而非「将耗尽」。 */
    public static final String ITEM_REASON_EXHAUSTED = "EXHAUSTED";

    /** item reason：窗口内零消耗，无法估计速率。 */
    public static final String ITEM_REASON_NO_CONSUMPTION = "NO_CONSUMPTION";

    /** item reason：置信度 LOW，按 P1 约定强制不给出耗尽时间。 */
    public static final String ITEM_REASON_LOW_CONFIDENCE = "LOW_CONFIDENCE";

    /** item reason：按当前速率耗尽时间越过本窗口终点，跨窗口不外推。 */
    public static final String ITEM_REASON_NEXT_WINDOW_NO_EXHAUST = "NEXT_WINDOW_NO_EXHAUST";

    /**
     * confidence 阈值（P1，写进注释防调参遗漏）：窗口已流逝比例（elapsed / windowLength）
     * ≥ 0.5 且已有用量 → HIGH；≥ 0.2 且已有用量 → MEDIUM；否则 LOW。LOW 时强制
     * {@code exhaustedAt = null}——开局 1 分钟的高速率不报「3 分钟后耗尽」。
     */
    static final double HIGH_RATIO = 0.5d;
    static final double MEDIUM_RATIO = 0.2d;

    private final QuotaEnforcementService enforcementService;
    private final QuotaLedgerService ledgerService;
    /**
     * 平台总览费用视图「已用金额」数据源：按 Key+窗口从 token_usage 快照列求和。
     * 可为 null（纯账本测试装配）——此时 cost 恒 null，不影响预测主逻辑。
     */
    private final TokenUsageRepository tokenUsageRepository;
    private final Clock clock;

    /**
     * Spring 装配入口：容器无 {@link Clock} bean（与 {@code QuotaEnforcementService} /
     * {@code QuotaLedgerService} 同款取舍），用系统默认时钟；测试走可注入时钟构造器。
     */
    @Autowired
    public QuotaForecastService(final QuotaEnforcementService enforcementService,
                                final QuotaLedgerService ledgerService,
                                final TokenUsageRepository tokenUsageRepository) {
        this(enforcementService, ledgerService, tokenUsageRepository, Clock.systemDefaultZone());
    }

    /**
     * 可注入时钟的构造器，便于测试固定窗口边界。
     * <p>旧 3 参签名（enforcement, ledger, clock）保持兼容：repository 传 null，cost 恒 null。</p>
     */
    public QuotaForecastService(final QuotaEnforcementService enforcementService,
                                final QuotaLedgerService ledgerService,
                                final Clock clock) {
        this(enforcementService, ledgerService, null, clock);
    }

    /** 全参构造器：测试可注入 repository 验证「已用金额」。 */
    public QuotaForecastService(final QuotaEnforcementService enforcementService,
                                final QuotaLedgerService ledgerService,
                                final TokenUsageRepository tokenUsageRepository,
                                final Clock clock) {
        this.enforcementService = enforcementService;
        this.ledgerService = ledgerService;
        this.tokenUsageRepository = tokenUsageRepository;
        this.clock = clock;
    }

    /**
     * 预测指定 API Key 在指定窗口的额度耗尽时间。
     *
     * @param apiKeyId API Key ID，不能为空（控制器已校验）
     * @param window   窗口类型，不能为空（控制器已校验）
     * @return 预测响应（items + reason，边界语义见类注释）
     */
    public Mono<QuotaForecastResponse> forecast(final String apiKeyId, final QuotaWindow window) {
        return Mono.fromCallable(() -> compute(apiKeyId, window))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private QuotaForecastResponse compute(final String apiKeyId, final QuotaWindow window) {
        if (!ledgerService.isEnabled()) {
            return new QuotaForecastResponse(List.of(), REASON_LEDGER_DISABLED);
        }
        final Optional<QuotaEnforcementService.ApiKeyQuotaView> view =
                enforcementService.readApiKeyQuota(apiKeyId);
        if (view.isEmpty()) {
            return new QuotaForecastResponse(List.of(), REASON_API_KEY_NOT_FOUND);
        }
        // 维度桶与落账口径一致（QuotaEnforcementService 同款构造），tenantId 来自 Key 配置
        final QuotaDimension dimension = QuotaDimension.ofApiKey(apiKeyId, view.get().tenantId());
        final Optional<QuotaUsage> usage = ledgerService.usage(dimension, window);
        if (usage.isEmpty()) {
            return new QuotaForecastResponse(List.of(), REASON_NO_USAGE);
        }
        // 费用视图「已用金额」：按 Key+窗口从 token_usage 快照列求和（与预测同窗口）。
        // repository 为 null（纯账本装配）或窗口起点缺失时 cost=null，前端隐藏金额。
        final String cost = computeWindowCost(apiKeyId, usage.get().windowStart());
        return new QuotaForecastResponse(
                buildItems(apiKeyId, window, view.get().limits(), usage.get(), cost), null);
    }

    /**
     * 计算某 Key 自窗口起点至当前的已定价快照金额（¥，2 位 HALF_UP）。
     * <p>仅计 priceMissing=false 且双快照齐全的行；无已定价用量返回 null（未定价≠¥0）。</p>
     */
    private String computeWindowCost(final String apiKeyId, final LocalDateTime windowStart) {
        if (tokenUsageRepository == null || windowStart == null) {
            return null;
        }
        final LocalDateTime now = LocalDateTime.now(clock);
        if (windowStart.isAfter(now)) {
            return null;
        }
        try {
            final List<Object[]> rows = tokenUsageRepository.sumPricedAmountByApiKeyAndTimeRange(
                    apiKeyId, windowStart, now);
            if (rows == null || rows.isEmpty() || rows.get(0) == null) {
                return null;
            }
            final Object[] row = rows.get(0);
            final long pricedCount = row[1] instanceof Number ? ((Number) row[1]).longValue() : 0L;
            if (pricedCount <= 0 || !(row[0] instanceof BigDecimal)) {
                return null;
            }
            return ((BigDecimal) row[0]).setScale(2, RoundingMode.HALF_UP).toPlainString();
        } catch (final RuntimeException e) {
            // 费用是附加展示维度，查询失败不拖累预测主链路（fail-soft）
            log.warn("配额预测已用金额查询失败，金额维度降级隐藏: {}", e.toString());
            return null;
        }
    }

    private List<QuotaForecastItem> buildItems(final String apiKeyId,
                                               final QuotaWindow window,
                                               final QuotaLimitSet limits,
                                               final QuotaUsage usage,
                                               final String cost) {
        final LocalDateTime windowStart = usage.windowStart();
        final LocalDateTime now = LocalDateTime.now(clock);
        final LocalDateTime windowEnd = windowEnd(windowStart, window);
        // 已流逝分钟数：向下取整后最小 1，避免开局除零（方案 §4.2-4 口径）
        final long elapsedMinutes = Math.max(1L, Duration.between(windowStart, now).toMinutes());
        final long windowMinutes = Math.max(1L, Duration.between(windowStart, windowEnd).toMinutes());

        final List<QuotaForecastItem> items = new ArrayList<>(2);
        items.add(buildItem(apiKeyId, window, limits, usage, "REQUESTS",
                limits.maxRequests(window), usage.requestCount(), windowStart, now,
                windowEnd, elapsedMinutes, windowMinutes, cost));
        // MINUTE 窗口只产 REQUESTS（maxTokens(MINUTE) 恒 0，无 token 限额可预测）
        if (window != QuotaWindow.MINUTE) {
            items.add(buildItem(apiKeyId, window, limits, usage, "TOKENS",
                    limits.maxTokens(window), usage.tokenCount(), windowStart, now,
                    windowEnd, elapsedMinutes, windowMinutes, cost));
        }
        return items;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    private QuotaForecastItem buildItem(final String apiKeyId,
                                        final QuotaWindow window,
                                        final QuotaLimitSet limits,
                                        final QuotaUsage usage,
                                        final String metric,
                                        final long limit,
                                        final long used,
                                        final LocalDateTime windowStart,
                                        final LocalDateTime now,
                                        final LocalDateTime windowEnd,
                                        final long elapsedMinutes,
                                        final long windowMinutes,
                                        final String cost) {
        final double burnRate = (double) used / elapsedMinutes;
        final long remaining;
        final LocalDateTime exhaustedAt;
        final String confidence;
        final String reason;
        if (limit <= 0L) {
            // 方案 §4.2-6：limit <= 0（不限）→ remaining=-1、exhaustedAt=null、confidence=LOW
            remaining = -1L;
            exhaustedAt = null;
            confidence = "LOW";
            reason = ITEM_REASON_UNLIMITED;
        } else if (used >= limit) {
            // 已用满：是「已耗尽」而非「将耗尽」，同理不给预测时间（confidence=LOW）
            remaining = 0L;
            exhaustedAt = null;
            confidence = "LOW";
            reason = ITEM_REASON_EXHAUSTED;
        } else if (burnRate <= 0d) {
            // 零消耗无法估计速率，同理
            remaining = limit - used;
            exhaustedAt = null;
            confidence = "LOW";
            reason = ITEM_REASON_NO_CONSUMPTION;
        } else {
            confidence = confidence(elapsedMinutes, windowMinutes, used);
            remaining = limit - used;
            if ("LOW".equals(confidence)) {
                // LOW 强制 exhaustedAt = null：开局 1 分钟的高速率不报「3 分钟后耗尽」
                exhaustedAt = null;
                reason = ITEM_REASON_LOW_CONFIDENCE;
            } else {
                final long minutesToExhaust = (long) Math.ceil(remaining / burnRate);
                final LocalDateTime candidate = now.plusMinutes(minutesToExhaust);
                // 窗口钳制：越过本窗口终点即不外推（自然窗口，下一窗口用量与速率无关）
                if (!candidate.isBefore(windowEnd)) {
                    exhaustedAt = null;
                    reason = ITEM_REASON_NEXT_WINDOW_NO_EXHAUST;
                } else {
                    exhaustedAt = candidate;
                    reason = null;
                }
            }
        }
        return new QuotaForecastItem("API_KEY", apiKeyId, window.name(), metric,
                limits.maxRequests(window), limits.maxTokens(window),
                used, remaining, burnRate, exhaustedAt, confidence, reason, cost);
    }

    /**
     * 置信度判定（阈值与 LOW 语义见 {@link #HIGH_RATIO} 注释，勿只调常量不改调用方）。
     */
    private String confidence(final long elapsedMinutes, final long windowMinutes, final long used) {
        if (used <= 0L) {
            return "LOW";
        }
        final double ratio = (double) elapsedMinutes / windowMinutes;
        if (ratio >= HIGH_RATIO) {
            return "HIGH";
        }
        return ratio >= MEDIUM_RATIO ? "MEDIUM" : "LOW";
    }

    private LocalDateTime windowEnd(final LocalDateTime windowStart, final QuotaWindow window) {
        switch (window) {
            case MINUTE:
                return windowStart.plusMinutes(1L);
            case HOUR:
                return windowStart.plusHours(1L);
            case MONTH:
                return windowStart.plusMonths(1L);
            default:
                return windowStart.plusDays(1L);
        }
    }
}
