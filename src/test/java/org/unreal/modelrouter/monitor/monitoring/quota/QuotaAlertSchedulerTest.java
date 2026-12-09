/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.quota;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertEvaluator;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertTarget;
import org.unreal.modelrouter.auth.security.quota.QuotaDimension;
import org.unreal.modelrouter.auth.security.quota.QuotaEnforcementService;
import org.unreal.modelrouter.auth.security.quota.QuotaLimitSet;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.common.scheduling.ScheduledTaskLock;
import org.unreal.modelrouter.config.service.ModelQuotaService;
import org.unreal.modelrouter.monitor.dto.QuotaForecastItem;
import org.unreal.modelrouter.router.pool.PoolSelector;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * {@link QuotaAlertScheduler} 单测（QA-2）：三类目标枚举 + 扫描落库统计 + dedupKey 租户段。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QuotaAlertScheduler 扫描")
class QuotaAlertSchedulerTest {

    @Mock
    private QuotaAlertEvaluator evaluator;
    @Mock
    private QuotaAlertEmitter emitter;
    @Mock
    private ScheduledTaskLock taskLock;
    @Mock
    private ApiKeyService apiKeyService;
    @Mock
    private QuotaEnforcementService enforcementService;
    @Mock
    private PoolSelector poolSelector;
    @Mock
    private ModelQuotaService modelQuotaService;

    private QuotaAlertScheduler scheduler;

    @BeforeEach
    void setUp() {
        final QuotaAlertProperties properties = new QuotaAlertProperties();
        scheduler = new QuotaAlertScheduler(evaluator, emitter, properties, taskLock,
                apiKeyService, enforcementService, poolSelector, modelQuotaService);

        when(apiKeyService.getApiKeyCache()).thenReturn(new HashMap<>());
        when(apiKeyService.getKeyIdIndex()).thenReturn(new HashMap<>());
        when(poolSelector.getAllPools()).thenReturn(List.of());
        when(modelQuotaService.listAll()).thenReturn(List.of());
        when(evaluator.evaluate(any())).thenReturn(Mono.just(List.of()));
        when(emitter.emitThreshold(any(), anyString())).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("无目标：扫描落库 0 条")
    void scan_noTargets() {
        assertEquals(0, scheduler.scanReactive().block());
    }

    @Test
    @DisplayName("一个 API_KEY 目标触发 1 条信号：落库统计 1")
    void scan_apiKeyTarget_emits() {
        final Map<String, ApiKey> cache = new HashMap<>();
        final Map<String, String> index = new HashMap<>();
        final ApiKey key = ApiKey.builder()
                .keyId("key-1").keyHash("h1").quotaAlertThreshold(0.8).dailyRequestLimit(100L).build();
        cache.put("h1", key);
        index.put("key-1", "h1");
        when(apiKeyService.getApiKeyCache()).thenReturn(cache);
        when(apiKeyService.getKeyIdIndex()).thenReturn(index);
        when(enforcementService.readApiKeyQuota("key-1")).thenReturn(java.util.Optional.of(
                new QuotaEnforcementService.ApiKeyQuotaView(
                        new QuotaLimitSet(0, 0, 0, 100, 0, 0, 0), "tenant-a")));

        final QuotaAlertSignal signal = new QuotaAlertSignal("API_KEY", "key-1", "tenant-a",
                "DAY", "REQUESTS", 90, 100, 90.0, 0.8, false);
        when(evaluator.evaluate(any())).thenReturn(Mono.just(List.of(signal)));

        assertEquals(1, scheduler.scanReactive().block());
    }

    @Test
    @DisplayName("dedupKey 格式：quota:{type}:{tenant}:{id}:{window}:{metric}")
    void dedupKey_format() {
        final QuotaAlertSignal signal = new QuotaAlertSignal("API_KEY", "key-1", "tenant-a",
                "DAY", "REQUESTS", 90, 100, 90.0, 0.8, false);
        assertEquals("quota:API_KEY:tenant-a:key-1:day:requests",
                QuotaAlertScheduler.dedupKeyOf(signal));
        assertTrue(QuotaAlertScheduler.dedupKeyOf(signal).startsWith("quota:"));
    }

    @Test
    @DisplayName("QA-3 预测触发：正常预测 + MEDIUM/HIGH + exhaustedAt 在 horizon 内")
    void forecast_shouldEmit() {
        final java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 12, 9, 14, 0);
        final QuotaForecastItem hit = new QuotaForecastItem("API_KEY", "key-1", "DAY", "TOKENS",
                0, 1000, 780, 220, 12.4, now.plusHours(4), "MEDIUM", null);
        assertTrue(QuotaAlertScheduler.shouldEmitForecast(hit, now, 24));

        final QuotaForecastItem high = new QuotaForecastItem("API_KEY", "key-1", "MONTH", "TOKENS",
                0, 1000, 800, 200, 5.0, now.plusHours(1), "HIGH", null);
        assertTrue(QuotaAlertScheduler.shouldEmitForecast(high, now, 24));
    }

    @Test
    @DisplayName("QA-3 预测不触发：LOW / 超 horizon / 有 reason / 无 exhaustedAt / HOUR 窗口")
    void forecast_shouldNotEmit() {
        final java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 12, 9, 14, 0);
        assertFalse(QuotaAlertScheduler.shouldEmitForecast(
                item(now.plusHours(4), "LOW", null, "DAY"), now, 24), "LOW 不触发");
        assertFalse(QuotaAlertScheduler.shouldEmitForecast(
                item(now.plusHours(48), "HIGH", null, "DAY"), now, 24), "超 horizon 不触发");
        assertFalse(QuotaAlertScheduler.shouldEmitForecast(
                item(now.plusHours(1), "HIGH", "NO_USAGE", "DAY"), now, 24), "有 reason 不触发");
        assertFalse(QuotaAlertScheduler.shouldEmitForecast(
                item(null, "HIGH", null, "DAY"), now, 24), "无 exhaustedAt 不触发");
        assertFalse(QuotaAlertScheduler.shouldEmitForecast(
                item(now.plusHours(1), "HIGH", null, "HOUR"), now, 24), "HOUR 窗口不触发");
    }

    @Test
    @DisplayName("QA-3 预测 dedupKey：每对象每窗口每天一条")
    void forecastDedupKey_format() {
        final java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 12, 9, 14, 0);
        final QuotaForecastItem item = item(now.plusHours(2), "HIGH", null, "DAY");
        assertEquals("quota:forecast:key-1:day:20261209",
                QuotaAlertScheduler.forecastDedupKey(item, now));
    }

    private static QuotaForecastItem item(java.time.LocalDateTime exhaustedAt, String confidence,
                                          String reason, String window) {
        return new QuotaForecastItem("API_KEY", "key-1", window, "TOKENS",
                0, 1000, 800, 200, 5.0, exhaustedAt, confidence, reason);
    }
}
