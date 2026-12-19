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
import org.unreal.modelrouter.auth.security.quota.InMemoryQuotaLedgerRepository;
import org.unreal.modelrouter.auth.security.quota.QuotaDimension;
import org.unreal.modelrouter.auth.security.quota.QuotaEnforcementService;
import org.unreal.modelrouter.auth.security.quota.QuotaLedgerService;
import org.unreal.modelrouter.auth.security.quota.QuotaProperties;
import org.unreal.modelrouter.auth.security.quota.QuotaRequest;
import org.unreal.modelrouter.auth.security.quota.QuotaWindow;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.monitor.dto.QuotaForecastItem;
import org.unreal.modelrouter.monitor.dto.QuotaForecastResponse;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * {@link QuotaForecastService} 边界测试（实施方案 §4.4 七类 + v1.2 补充断言）。
 *
 * <p>复用 {@link InMemoryQuotaLedgerRepository} 与固定时钟（2026-03-14 13:45:30），
 * 与 {@code QuotaEnforcementServiceTest} 同款夹具；预测全部走本地账本，无 Redis。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QuotaForecastService 配额触顶预测测试")
class QuotaForecastServiceTest {

    private static final String KEY_ID = "key-1";
    private static final String KEY_HASH = "hash-key-1";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** 固定时刻：DAY 窗口已流逝 825 分钟 / 1440 分钟（ratio≈0.57 → HIGH）。 */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 14, 13, 45, 30);

    @Mock
    private ApiKeyService apiKeyService;

    private QuotaProperties properties;
    private QuotaLedgerService ledgerService;
    private QuotaForecastService forecastService;
    private Map<String, ApiKey> apiKeyCache;
    private Map<String, String> keyIdIndex;

    @BeforeEach
    void setUp() {
        final Clock clock = Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE);
        properties = new QuotaProperties();
        properties.setEnabled(true);
        apiKeyCache = new HashMap<>();
        keyIdIndex = new HashMap<>();
        when(apiKeyService.getApiKeyCache()).thenReturn(apiKeyCache);
        when(apiKeyService.getKeyIdIndex()).thenReturn(keyIdIndex);

        final InMemoryQuotaLedgerRepository repository = InMemoryQuotaLedgerRepository.create();
        ledgerService = new QuotaLedgerService(repository.proxy(), properties, clock);
        final QuotaEnforcementService enforcementService =
                new QuotaEnforcementService(ledgerService, properties, apiKeyService, clock);
        forecastService = new QuotaForecastService(enforcementService, ledgerService, clock);
    }

    // ==================== 顶层边界：账本关闭 / Key 不存在 / 无账本行 ====================

    @Test
    @DisplayName("账本未启用：返回 LEDGER_DISABLED，items 为空，不抛异常")
    void ledgerDisabled() {
        properties.setEnabled(false);
        registerApiKey(100L, 1000L);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        assertEquals(QuotaForecastService.REASON_LEDGER_DISABLED, response.reason());
        assertTrue(response.items().isEmpty());
    }

    @Test
    @DisplayName("Key 不存在：返回 API_KEY_NOT_FOUND，与「Key 存在但不限额」严格区分")
    void apiKeyNotFound() {
        final QuotaForecastResponse response = forecastService
                .forecast("missing-key", QuotaWindow.DAY).block();

        assertEquals(QuotaForecastService.REASON_API_KEY_NOT_FOUND, response.reason());
        assertTrue(response.items().isEmpty());
    }

    @Test
    @DisplayName("Key 存在但当前窗口无账本行：返回 NO_USAGE")
    void noUsage() {
        registerApiKey(100L, 1000L);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        assertEquals(QuotaForecastService.REASON_NO_USAGE, response.reason());
        assertTrue(response.items().isEmpty());
    }

    // ==================== 正常预测（HIGH 置信度 + 窗口内耗尽） ====================

    @Test
    @DisplayName("DAY 窗口正常预测：HIGH 置信度，exhaustedAt 用返回的 windowStart 计算")
    void normalForecastHighConfidence() {
        registerApiKey(100L, 1000L);
        seed(80, 0);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        assertNull(response.reason());
        assertEquals(2, response.items().size());
        final QuotaForecastItem requests = item(response, "REQUESTS");
        assertEquals(100L, requests.requestLimit());
        assertEquals(80L, requests.used());
        assertEquals(20L, requests.remaining());
        assertEquals("HIGH", requests.confidence());
        // elapsed = 825 分钟，burnRate = 80/825；remaining 20 → ceil(206.25) = 207 分钟
        assertEquals(NOW.plusMinutes(207L), requests.exhaustedAt());
        assertNull(requests.reason());
        // 双指标同返回：TOKENS 条目也携带 requestLimit / tokenLimit
        final QuotaForecastItem tokens = item(response, "TOKENS");
        assertEquals(100L, tokens.requestLimit());
        assertEquals(1000L, tokens.tokenLimit());
    }

    @Test
    @DisplayName("费用视图：注入 repository 时预测条目携带本窗口已定价金额（2 位 HALF_UP），未定价保持 null")
    void forecastWithWindowCost() {
        final TokenUsageRepository tokenUsageRepository = org.mockito.Mockito.mock(TokenUsageRepository.class);
        final Clock clock = Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE);
        final QuotaForecastService service = new QuotaForecastService(
                new QuotaEnforcementService(ledgerService, properties, apiKeyService, clock),
                ledgerService, tokenUsageRepository, clock);
        registerApiKey(100L, 1000L);
        seed(80, 0);

        when(tokenUsageRepository.sumPricedAmountByApiKeyAndTimeRange(org.mockito.ArgumentMatchers.eq(KEY_ID),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.<Object[]>of(new Object[]{new BigDecimal("3.456"), 2L}));

        final QuotaForecastResponse response = service.forecast(KEY_ID, QuotaWindow.DAY).block();

        assertEquals(2, response.items().size());
        assertEquals("3.46", item(response, "REQUESTS").cost());
        assertEquals("3.46", item(response, "TOKENS").cost());
    }

    @Test
    @DisplayName("费用视图：无可计价用量（pricedCount=0）时 cost 为 null（未定价≠¥0）")
    void forecastWithoutPricedCost() {
        final TokenUsageRepository tokenUsageRepository = org.mockito.Mockito.mock(TokenUsageRepository.class);
        final Clock clock = Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE);
        final QuotaForecastService service = new QuotaForecastService(
                new QuotaEnforcementService(ledgerService, properties, apiKeyService, clock),
                ledgerService, tokenUsageRepository, clock);
        registerApiKey(100L, 1000L);
        seed(80, 0);

        when(tokenUsageRepository.sumPricedAmountByApiKeyAndTimeRange(org.mockito.ArgumentMatchers.eq(KEY_ID),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.<Object[]>of(new Object[]{BigDecimal.ZERO, 0L}));

        final QuotaForecastResponse response = service.forecast(KEY_ID, QuotaWindow.DAY).block();
        assertNull(item(response, "REQUESTS").cost());
    }

    @Test
    @DisplayName("租户维桶对齐：Key 带 tenantId 时用 ofApiKey(keyId, tenantId) 命中账本行")    void tenantAlignedDimension() {
        registerApiKeyWithTenant(100L, 1000L, "t-1");
        seedWithTenant(80, 0, "t-1");

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        // 若维度桶没带租户，行级过滤下读不到账本行，会退化为 NO_USAGE
        assertNull(response.reason());
        assertEquals(80L, item(response, "REQUESTS").used());
    }

    // ==================== 置信度与钳制边界 ====================

    @Test
    @DisplayName("样本不足（窗口开局）：LOW 置信度强制 exhaustedAt = null（LOW_CONFIDENCE）")
    void lowConfidenceSuppressesForecast() {
        registerApiKey(100L, 1000L);
        seed(80, 0);
        // 把固定时钟拨到当天 00:10（ratio = 10/1440 < 0.2）——重建服务以换时钟
        final LocalDateTime early = LocalDateTime.of(2026, 3, 14, 0, 10, 0);
        rebuildWithClock(early);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        final QuotaForecastItem requests = item(response, "REQUESTS");
        assertEquals("LOW", requests.confidence());
        assertNull(requests.exhaustedAt());
        assertEquals(QuotaForecastService.ITEM_REASON_LOW_CONFIDENCE, requests.reason());
    }

    @Test
    @DisplayName("零消耗：burnRate = 0，返回 NO_CONSUMPTION，不预测耗尽时间")
    void zeroConsumption() {
        registerApiKey(0L, 1000L);
        seed(10, 0); // 只产请求用量，tokenCount = 0

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        final QuotaForecastItem tokens = item(response, "TOKENS");
        assertEquals(0L, tokens.used());
        assertEquals(0.0d, tokens.burnRatePerMinute());
        assertNull(tokens.exhaustedAt());
        assertEquals(QuotaForecastService.ITEM_REASON_NO_CONSUMPTION, tokens.reason());
    }

    @Test
    @DisplayName("未设限（limit <= 0）：remaining = -1、UNLIMITED、不预测耗尽时间")
    void unlimitedLimit() {
        registerApiKey(0L, 0L);
        seed(1, 0);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        final QuotaForecastItem requests = item(response, "REQUESTS");
        assertEquals(-1L, requests.remaining());
        assertEquals("LOW", requests.confidence());
        assertNull(requests.exhaustedAt());
        assertEquals(QuotaForecastService.ITEM_REASON_UNLIMITED, requests.reason());
    }

    @Test
    @DisplayName("已用满（remaining = 0）：返回 EXHAUSTED，不给「将耗尽」时间")
    void alreadyExhausted() {
        registerApiKey(80L, 1000L);
        seed(80, 0);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.DAY).block();

        final QuotaForecastItem requests = item(response, "REQUESTS");
        assertEquals(0L, requests.remaining());
        assertNull(requests.exhaustedAt());
        assertEquals(QuotaForecastService.ITEM_REASON_EXHAUSTED, requests.reason());
    }

    @Test
    @DisplayName("跨窗钳制：速率慢到越过窗口终点时返回 NEXT_WINDOW_NO_EXHAUST")
    void clampToWindowEnd() {
        // 月窗口：windowStart = 3/1 00:00，已流逝约 13.5 天；used=10、limit=100000
        // → minutesToExhaust 远超窗口剩余 → 钳制
        registerApiKeyWithMonthly(100000L);
        seed(10, 0);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.MONTH).block();

        final QuotaForecastItem requests = item(response, "REQUESTS");
        assertEquals("MEDIUM", requests.confidence());
        assertNull(requests.exhaustedAt());
        assertEquals(QuotaForecastService.ITEM_REASON_NEXT_WINDOW_NO_EXHAUST, requests.reason());
    }

    @Test
    @DisplayName("MINUTE 窗口只产 REQUESTS 条目（maxTokens(MINUTE) 恒 0）")
    void minuteWindowOnlyRequests() {
        registerApiKeyWithRate(10L);
        seed(5, 0);

        final QuotaForecastResponse response = forecastService
                .forecast(KEY_ID, QuotaWindow.MINUTE).block();

        assertNull(response.reason());
        assertEquals(1, response.items().size());
        assertEquals("REQUESTS", response.items().get(0).metric());
    }

    // ==================== 夹具 ====================

    private void registerApiKey(final long dailyRequestLimit, final long dailyTokenLimit) {
        apiKeyCache.put(KEY_HASH, ApiKey.builder()
                .keyId(KEY_ID)
                .keyHash(KEY_HASH)
                .dailyRequestLimit(dailyRequestLimit)
                .dailyTokenLimit(dailyTokenLimit)
                .build());
        keyIdIndex.put(KEY_ID, KEY_HASH);
    }

    private void registerApiKeyWithTenant(final long dailyRequestLimit,
                                          final long dailyTokenLimit,
                                          final String tenantId) {
        apiKeyCache.put(KEY_HASH, ApiKey.builder()
                .keyId(KEY_ID)
                .keyHash(KEY_HASH)
                .dailyRequestLimit(dailyRequestLimit)
                .dailyTokenLimit(dailyTokenLimit)
                .tenantId(tenantId)
                .build());
        keyIdIndex.put(KEY_ID, KEY_HASH);
    }

    private void registerApiKeyWithMonthly(final long monthlyRequestLimit) {
        apiKeyCache.put(KEY_HASH, ApiKey.builder()
                .keyId(KEY_ID)
                .keyHash(KEY_HASH)
                .monthlyRequestLimit(monthlyRequestLimit)
                .build());
        keyIdIndex.put(KEY_ID, KEY_HASH);
    }

    private void registerApiKeyWithRate(final long rateLimitPerMinute) {
        apiKeyCache.put(KEY_HASH, ApiKey.builder()
                .keyId(KEY_ID)
                .keyHash(KEY_HASH)
                .rateLimitPerMinute((int) rateLimitPerMinute)
                .build());
        keyIdIndex.put(KEY_ID, KEY_HASH);
    }

    private void seed(final int requests, final long tokensPerRequest) {
        seedWithTenant(requests, tokensPerRequest, null);
    }

    private void seedWithTenant(final int requests, final long tokensPerRequest, final String tenantId) {
        final QuotaDimension dimension = QuotaDimension.ofApiKey(KEY_ID, tenantId);
        for (int i = 0; i < requests; i++) {
            ledgerService.reserve(QuotaRequest.of(dimension, tokensPerRequest));
        }
    }

    private void rebuildWithClock(final LocalDateTime now) {
        final Clock clock = Clock.fixed(now.atZone(ZONE).toInstant(), ZONE);
        final InMemoryQuotaLedgerRepository repository = InMemoryQuotaLedgerRepository.create();
        ledgerService = new QuotaLedgerService(repository.proxy(), properties, clock);
        final QuotaEnforcementService enforcementService =
                new QuotaEnforcementService(ledgerService, properties, apiKeyService, clock);
        forecastService = new QuotaForecastService(enforcementService, ledgerService, clock);
        // 用量在新账本里重新种（窗口起点与新时钟对齐）
        seed(80, 0);
    }

    private QuotaForecastItem item(final QuotaForecastResponse response, final String metric) {
        return response.items().stream()
                .filter(i -> metric.equals(i.metric()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少 " + metric + " 条目"));
    }
}
