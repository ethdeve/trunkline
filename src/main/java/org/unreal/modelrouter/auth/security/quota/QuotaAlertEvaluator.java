/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.quota;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 配额告警统一判定组件（OSS-配额告警闭环 QA-1）。
 *
 * <p>把原先散落在 {@code ApiKey.isQuotaAlertTriggered()}（只判 DAY）与
 * {@code ApiKeyQuotaService}（daily 角标）、以及两个「死字段」（虚拟模型池 / 厂商模型的
 * {@code quotaAlertThreshold} 存了不消费）里的阈值判定，统一到一个组件：
 * <b>三对象（密钥 / 虚拟模型 / 厂商模型）× 三窗口（HOUR/DAY/MONTH）× 双指标
 * （REQUESTS/TOKENS）</b>。</p>
 *
 * <p><b>判定语义</b>（沿用 {@code ApiKey.isQuotaAlertTriggered} 既有约定并推广）：</p>
 * <ul>
 *   <li>{@code limit <= 0} = 不限制 → 不判定；</li>
 *   <li>{@code threshold <= 0 || threshold >= 1.0} = 禁用告警 → 不判定（表单滑杆 0~1）；</li>
 *   <li>触发条件 {@code used >= limit × threshold}，{@code critical = used >= limit}
 *       （已触顶仍被 429 拒绝的状态，供出口升 severity）；</li>
 *   <li>账本禁用 / 用量行不存在 → 空信号（fail-quiet，与 forecast 的
 *       LEDGER_DISABLED / NO_USAGE 同口径）；</li>
 *   <li>MINUTE 窗口明确不参与（速率类噪声大，方案 §2.2 诚实划界）。</li>
 * </ul>
 *
 * <p><b>阻塞读隔离</b>：{@code usage()} 是同步阻塞读，整体切到
 * {@link Schedulers#boundedElastic()}，与 {@code QuotaForecastService} 同款，不阻塞事件循环。</p>
 *
 * <p><b>时钟注入</b>：双构造器——Spring 用系统时钟（容器无 Clock bean，V0-3 已踩坑），
 * 测试传固定 Clock 便于窗口边界断言。本类当前仅用 clock 预留给后续预测扩展；
 * 阈值判定本身不依赖时钟（用量来自账本窗口快照）。</p>
 *
 * @author Trunkline Team
 */
@Service
public class QuotaAlertEvaluator {

    /** 参与告警判定的窗口（MINUTE 明确不参与，见类注释）。 */
    private static final List<QuotaWindow> WINDOWS =
            List.of(QuotaWindow.HOUR, QuotaWindow.DAY, QuotaWindow.MONTH);

    private final QuotaLedgerService ledgerService;
    private final Clock clock;

    /**
     * Spring 装配入口：容器无 {@link Clock} bean，用系统默认时钟。
     */
    @Autowired
    public QuotaAlertEvaluator(final QuotaLedgerService ledgerService) {
        this(ledgerService, Clock.systemDefaultZone());
    }

    /**
     * 可注入时钟的构造器，便于测试。
     */
    public QuotaAlertEvaluator(final QuotaLedgerService ledgerService, final Clock clock) {
        this.ledgerService = ledgerService;
        this.clock = clock;
    }

    /**
     * 单目标全窗口判定：遍历 HOUR → DAY → MONTH，每窗口判 REQUESTS / TOKENS 两指标。
     *
     * @param target 判定目标（维度 + 限额 + 对象标识）
     * @return 触发的信号列表，未触发 / 账本不可用 / 不限额时为空
     */
    public Mono<List<QuotaAlertSignal>> evaluate(final QuotaAlertTarget target) {
        return Mono.fromCallable(() -> compute(target)).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 单目标单窗口判定（供预测型告警 / 精确控制窗口的场景复用）。
     *
     * @param target 判定目标
     * @param window 指定窗口（MINUTE 传入也返回空）
     * @return 该窗口触发的信号列表
     */
    public Mono<List<QuotaAlertSignal>> evaluateWindow(final QuotaAlertTarget target,
                                                        final QuotaWindow window) {
        return Mono.fromCallable(() -> {
            if (window == QuotaWindow.MINUTE) {
                return List.<QuotaAlertSignal>of();
            }
            return evaluateWindowSync(target, window);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private List<QuotaAlertSignal> compute(final QuotaAlertTarget target) {
        if (target == null || target.limits() == null || !ledgerService.isEnabled()) {
            return List.of();
        }
        final List<QuotaAlertSignal> signals = new ArrayList<>(4);
        for (final QuotaWindow window : WINDOWS) {
            signals.addAll(evaluateWindowSync(target, window));
        }
        return List.copyOf(signals);
    }

    private List<QuotaAlertSignal> evaluateWindowSync(final QuotaAlertTarget target,
                                                       final QuotaWindow window) {
        final QuotaLimitSet limits = target.limits();
        final Optional<QuotaUsage> usageOpt = ledgerService.usage(target.dimension(), window);
        // 账本禁用 / 无用量行 → fail-quiet（与 forecast NO_USAGE 同口径）
        if (usageOpt.isEmpty()) {
            return List.of();
        }
        final QuotaUsage usage = usageOpt.get();
        final List<QuotaAlertSignal> signals = new ArrayList<>(2);
        addSignal(signals, target, window, "REQUESTS",
                limits.maxRequests(window), usage.requestCount());
        addSignal(signals, target, window, "TOKENS",
                limits.maxTokens(window), usage.tokenCount());
        return List.copyOf(signals);
    }

    private void addSignal(final List<QuotaAlertSignal> signals,
                           final QuotaAlertTarget target,
                           final QuotaWindow window,
                           final String metric,
                           final long limit,
                           final long used) {
        if (!isThresholdTriggered(limit, target.threshold(), used)) {
            return;
        }
        final double usedPercent = (double) used / limit * 100d;
        // tenant 取自维度（已含租户），供 emitter 构造 dedupKey 的租户段（§4.3 v1.2）。
        final String tenant = target.dimension() == null ? "default" : target.dimension().tenantId();
        signals.add(new QuotaAlertSignal(
                target.targetType(), target.targetId(), tenant, window.name(), metric,
                used, limit, usedPercent, target.threshold(), used >= limit));
    }

    /**
     * 阈值触发判定（同步纯函数，判定口径的单一真相源）。
     *
     * <p>供告警扫描与旧角标接口 {@code ApiKeyQuotaService} 共用，避免两处各写一套判定
     * 产生口径漂移（QA-1 的核心目标）。语义：</p>
     * <ul>
     *   <li>{@code limit <= 0} = 不限制 → false；</li>
     *   <li>{@code threshold <= 0 || threshold >= 1.0} = 禁用告警 → false；</li>
     *   <li>{@code used >= limit × threshold} → true。</li>
     * </ul>
     *
     * @param limit     限额（{@code <= 0} 不限）
     * @param threshold 告警阈值（0~1）
     * @param used      已用量
     * @return 是否触发
     */
    public static boolean isThresholdTriggered(final long limit, final double threshold, final long used) {
        if (limit <= 0L || threshold <= 0d || threshold >= 1.0d) {
            return false;
        }
        return used >= limit * threshold;
    }
}
