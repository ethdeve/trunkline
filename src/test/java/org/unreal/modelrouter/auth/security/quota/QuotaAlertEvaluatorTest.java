/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.quota;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link QuotaAlertEvaluator} 单测（QA-1 门槛）。
 *
 * <p>覆盖：三对象 × 三窗口 × 双指标、阈值边界、禁用语义、账本不可用 fail-quiet、
 * MINUTE 不参与、critical 触顶标记，以及显式租户维度断言（隔离修复后 ofGroupAndModel /
 * ofModel 支持显式 tenantId，evaluator 按传入维度判定，不丢租户）。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QuotaAlertEvaluator 统一阈值判定")
class QuotaAlertEvaluatorTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(LocalDateTime.of(2026, 12, 9, 10, 30).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private static final LocalDateTime WINDOW_START =
            LocalDateTime.of(2026, 12, 9, 10, 0);

    @Mock
    private QuotaLedgerService ledgerService;

    private QuotaAlertEvaluator evaluator;

    @BeforeEach
    void setUp() {
        evaluator = new QuotaAlertEvaluator(ledgerService, FIXED_CLOCK);
        when(ledgerService.isEnabled()).thenReturn(true);
    }

    @Test
    @DisplayName("三窗口双指标：HOUR/DAY/MONTH 各触发 REQUESTS+TOKENS 共 6 条")
    void evaluate_allWindowsBothMetrics() {
        final QuotaLimitSet limits = new QuotaLimitSet(0, 100, 1000, 100, 1000, 100, 1000);
        // 每个窗口请求 90（限 100，阈值 0.8 → 触发）、token 900（限 1000 → 触发）
        when(ledgerService.usage(any(), any())).thenAnswer(inv -> {
            final QuotaWindow w = inv.getArgument(1);
            return Optional.of(new QuotaUsage(inv.getArgument(0), w, WINDOW_START, 90L, 900L));
        });

        final List<QuotaAlertSignal> signals =
                evaluator.evaluate(apiKeyTarget(QuotaDimension.ofApiKey("key-1", "t-a"), limits, 0.8)).block();

        assertEquals(6, signals.size());
        assertEquals(3, signals.stream().filter(s -> s.metric().equals("REQUESTS")).count());
        assertEquals(3, signals.stream().filter(s -> s.metric().equals("TOKENS")).count());
        assertEquals(List.of("HOUR", "DAY", "MONTH"),
                signals.stream().map(QuotaAlertSignal::window).distinct().toList());
    }

    @Test
    @DisplayName("阈值边界：used 恰好等于 limit*threshold 触发；差一个不触发")
    void threshold_boundary() {
        final QuotaLimitSet limits = new QuotaLimitSet(0, 0, 0, 100, 0, 0, 0); // DAY 请求限 100
        when(ledgerService.usage(any(), any())).thenReturn(
                Optional.of(new QuotaUsage(QuotaDimension.ofApiKey("k", "t"), QuotaWindow.DAY,
                        WINDOW_START, 80L, 0L)));
        assertEquals(1, evaluator.evaluate(apiKeyTarget(
                QuotaDimension.ofApiKey("k", "t"), limits, 0.8)).block().size(),
                "恰好 80% 应触发");

        when(ledgerService.usage(any(), any())).thenReturn(
                Optional.of(new QuotaUsage(QuotaDimension.ofApiKey("k", "t"), QuotaWindow.DAY,
                        WINDOW_START, 79L, 0L)));
        assertTrue(evaluator.evaluate(apiKeyTarget(
                QuotaDimension.ofApiKey("k", "t"), limits, 0.8)).block().isEmpty(),
                "79% 不触发");
    }

    @Test
    @DisplayName("禁用语义：threshold<=0 或 >=1 不判定；limit<=0 不限不判定")
    void evaluate_disabledSemantics() {
        final QuotaLimitSet limited = new QuotaLimitSet(0, 0, 0, 100, 0, 0, 0);
        when(ledgerService.usage(any(), any())).thenReturn(
                Optional.of(new QuotaUsage(QuotaDimension.ofApiKey("k", "t"), QuotaWindow.DAY,
                        WINDOW_START, 100L, 0L)));

        assertTrue(evaluator.evaluate(apiKeyTarget(QuotaDimension.ofApiKey("k", "t"), limited, 0.0)).block().isEmpty(),
                "threshold=0 禁用");
        assertTrue(evaluator.evaluate(apiKeyTarget(QuotaDimension.ofApiKey("k", "t"), limited, 1.0)).block().isEmpty(),
                "threshold=1 禁用");
        assertTrue(evaluator.evaluate(apiKeyTarget(QuotaDimension.ofApiKey("k", "t"), limited, 1.2)).block().isEmpty(),
                "threshold>1 禁用");
        final QuotaLimitSet unlimited = QuotaLimitSet.UNLIMITED;
        assertTrue(evaluator.evaluate(apiKeyTarget(
                QuotaDimension.ofApiKey("k", "t"), unlimited, 0.8)).block().isEmpty(),
                "limit=0 不限");
    }

    @Test
    @DisplayName("账本禁用 / 无用量行 / MINUTE 窗口 → fail-quiet 空信号")
    void evaluate_failQuiet() {
        final QuotaAlertTarget target = apiKeyTarget(
                QuotaDimension.ofApiKey("k", "t"), new QuotaLimitSet(0, 0, 0, 100, 0, 0, 0), 0.8);
        when(ledgerService.isEnabled()).thenReturn(false);
        assertTrue(evaluator.evaluate(target).block().isEmpty(), "账本禁用");

        when(ledgerService.isEnabled()).thenReturn(true);
        when(ledgerService.usage(any(), any())).thenReturn(Optional.empty());
        assertTrue(evaluator.evaluate(target).block().isEmpty(), "无用量行");

        assertTrue(evaluator.evaluateWindow(target, QuotaWindow.MINUTE).block().isEmpty(), "MINUTE 不参与");
    }

    @Test
    @DisplayName("critical：used>=limit 标记触顶，用于出口升 severity")
    void evaluate_criticalFlag() {
        final QuotaLimitSet limits = new QuotaLimitSet(0, 0, 0, 100, 100, 0, 0);
        when(ledgerService.usage(any(), any())).thenReturn(
                Optional.of(new QuotaUsage(QuotaDimension.ofApiKey("k", "t"), QuotaWindow.DAY,
                        WINDOW_START, 100L, 100L)));
        final List<QuotaAlertSignal> signals =
                evaluator.evaluate(apiKeyTarget(QuotaDimension.ofApiKey("k", "t"), limits, 0.8)).block();
        assertEquals(2, signals.size());
        assertTrue(signals.stream().allMatch(QuotaAlertSignal::critical), "触顶信号 critical=true");
    }

    @Test
    @DisplayName("显式租户维度：虚拟模型/厂商模型用带 tenantId 的工厂，判定不丢租户")
    void evaluate_explicitTenantDimension() {
        // 三窗口请求限额都为 100，每个窗口触发一条 REQUESTS → 共 3 条
        final QuotaLimitSet limits = new QuotaLimitSet(0, 100, 0, 100, 0, 100, 0);
        final QuotaDimension groupDim = QuotaDimension.ofGroupAndModel("pool-a", "", "tenant-b");
        final QuotaDimension modelDim = QuotaDimension.ofModel("gpt-x", "tenant-b");

        assertEquals("tenant-b", groupDim.tenantId());
        assertEquals("tenant-b", modelDim.tenantId());

        when(ledgerService.usage(any(), any())).thenAnswer(inv -> {
            final QuotaDimension dim = inv.getArgument(0);
            assertEquals("tenant-b", dim.tenantId(), "判定全程保留显式租户");
            return Optional.of(new QuotaUsage(dim, inv.getArgument(1), WINDOW_START, 90L, 0L));
        });

        final List<QuotaAlertSignal> groupSignals =
                evaluator.evaluate(new QuotaAlertTarget(groupDim, "VIRTUAL_MODEL", "pool-a", limits, 0.8)).block();
        assertEquals(3, groupSignals.size());
        assertTrue(groupSignals.stream().allMatch(s -> s.targetType().equals("VIRTUAL_MODEL")));

        final List<QuotaAlertSignal> modelSignals =
                evaluator.evaluate(new QuotaAlertTarget(modelDim, "MODEL", "gpt-x", limits, 0.8)).block();
        assertEquals(3, modelSignals.size());
        assertTrue(modelSignals.stream().allMatch(s -> s.targetType().equals("MODEL")));
    }

    @Test
    @DisplayName("isThresholdTriggered 同步纯函数口径（角标复用）")
    void isThresholdTriggered_contract() {
        assertTrue(QuotaAlertEvaluator.isThresholdTriggered(100L, 0.8, 80L));
        assertFalse(QuotaAlertEvaluator.isThresholdTriggered(100L, 0.8, 79L));
        assertFalse(QuotaAlertEvaluator.isThresholdTriggered(0L, 0.8, 80L), "不限");
        assertFalse(QuotaAlertEvaluator.isThresholdTriggered(100L, 0.0, 80L), "threshold=0 禁用");
        assertFalse(QuotaAlertEvaluator.isThresholdTriggered(100L, 1.0, 100L), "threshold=1 禁用");
    }

    private static QuotaAlertTarget apiKeyTarget(final QuotaDimension dimension,
                                                  final QuotaLimitSet limits,
                                                  final double threshold) {
        return new QuotaAlertTarget(dimension, "API_KEY", "key-1", limits, threshold);
    }
}
