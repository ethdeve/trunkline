/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.monitoring.quota;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertEvaluator;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertTarget;
import org.unreal.modelrouter.auth.security.quota.QuotaDimension;
import org.unreal.modelrouter.auth.security.quota.QuotaEnforcementService;
import org.unreal.modelrouter.auth.security.quota.QuotaLimitSet;
import org.unreal.modelrouter.auth.security.quota.QuotaWindow;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.common.dto.ModelQuotaDTO;
import org.unreal.modelrouter.common.scheduling.ScheduledTaskLock;
import org.unreal.modelrouter.config.service.ModelQuotaService;
import org.unreal.modelrouter.monitor.dto.QuotaForecastItem;
import org.unreal.modelrouter.monitor.dto.QuotaForecastResponse;
import org.unreal.modelrouter.router.pool.PoolSelector;
import org.unreal.modelrouter.router.pool.model.PoolDefinition;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 配额告警扫描触发器（OSS-配额告警闭环 QA-2）。
 *
 * <p>照 {@code SecurityAlertScheduler} 模式：{@code @Scheduled} + 跨副本排他锁 +
 * 失败只记日志不中断调度。每轮全量枚举三类配额对象，逐个经 {@link QuotaAlertEvaluator}
 * 判定，触发的信号交 {@link QuotaAlertEmitter} 落库（含去重/冷却/静默联动）。</p>
 *
 * <p><b>租户边界（§7-8 诚实边界）</b>：后台 {@code @Scheduled} 线程无 TenantContext，
 * 首版 VIRTUAL_MODEL 只扫 default 租户的池（{@code PoolSelector.getAllPools()} 无上下文回落
 * default）；API_KEY 走 Key 绑定租户的显式维度重载。dedupKey 已预留租户段，未来多租户遍历
 * 不改格式。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "trunkline.quota.alerts", name = "enabled", havingValue = "true")
public class QuotaAlertScheduler {

    /** 排他键：与其它定时任务互不影响。 */
    public static final String SCAN_LOCK_KEY = "quota.alerts.scan";

    private static final String T_API_KEY = "API_KEY";
    private static final String T_VIRTUAL_MODEL = "VIRTUAL_MODEL";
    private static final String T_MODEL = "MODEL";
    /** 首版 VIRTUAL_MODEL / MODEL 的归属租户（后台无上下文，见类注释）。 */
    private static final String DEFAULT_TENANT = "default";

    private final QuotaAlertEvaluator evaluator;
    private final QuotaAlertEmitter emitter;
    private final QuotaAlertProperties properties;
    private final ScheduledTaskLock taskLock;
    private final ApiKeyService apiKeyService;
    private final QuotaEnforcementService enforcementService;
    private final PoolSelector poolSelector;
    private final ModelQuotaService modelQuotaService;

    /** QA-3 预测服务：可选注入，缺失时跳过预测告警（不影响阈值型扫描）。 */
    @Autowired(required = false)
    private QuotaForecastService forecastService;

    @Autowired
    public QuotaAlertScheduler(final QuotaAlertEvaluator evaluator,
                               final QuotaAlertEmitter emitter,
                               final QuotaAlertProperties properties,
                               final ScheduledTaskLock taskLock,
                               final ApiKeyService apiKeyService,
                               final QuotaEnforcementService enforcementService,
                               final PoolSelector poolSelector,
                               final ModelQuotaService modelQuotaService) {
        this.evaluator = evaluator;
        this.emitter = emitter;
        this.properties = properties;
        this.taskLock = taskLock;
        this.apiKeyService = apiKeyService;
        this.enforcementService = enforcementService;
        this.poolSelector = poolSelector;
        this.modelQuotaService = modelQuotaService;
    }

    /**
     * 全量扫描：三对象 × evaluator 判定 → emitter 落库。
     */
    @Scheduled(fixedDelayString = "${trunkline.quota.alerts.scan-interval-ms:300000}")
    public void scan() {
        if (!taskLock.tryAcquire(SCAN_LOCK_KEY, Duration.ofMillis(properties.getScanIntervalMs()))) {
            return;
        }
        scanReactive()
                .then(scanForecastReactive())
                .onErrorResume(e -> {
                    log.warn("配额告警扫描失败（不影响下一轮）: {}", e.getMessage(), e);
                    return Mono.empty();
                })
                .subscribe();
    }

    /**
     * 扫描主流程（公开便于测试与手动触发）。
     *
     * @return 本轮落库的告警条数
     */
    public Mono<Integer> scanReactive() {
        final List<QuotaAlertTarget> targets = new ArrayList<>();
        collectApiKeyTargets(targets);
        collectVirtualModelTargets(targets);
        collectModelTargets(targets);

        return Flux.fromIterable(targets)
                .concatMap(target -> evaluator.evaluate(target)
                        .flatMapMany(Flux::fromIterable)
                        .concatMap(signal -> emitter.emitThreshold(signal, dedupKeyOf(signal)).thenReturn(1)))
                .reduce(0, Integer::sum)
                .doOnNext(count -> {
                    if (count > 0) {
                        log.info("配额告警扫描完成，本轮落库 {} 条", count);
                    }
                });
    }

    /**
     * QA-3 预测型告警扫描（仅 API_KEY × DAY/MONTH）。
     *
     * <p>每轮对 Key 逐个调 forecast，满足触发条件（正常预测 + confidence≥MEDIUM +
     * exhaustedAt 在 horizon 内）时交 emitter 落库，dedupKey 按对象每窗口每天一条。</p>
     *
     * @return 本轮预测告警落库条数
     */
    public Mono<Integer> scanForecastReactive() {
        if (forecastService == null) {
            return Mono.just(0);
        }
        final LocalDateTime now = LocalDateTime.now();
        final Map<String, String> index = apiKeyService.getKeyIdIndex();
        return Flux.fromIterable(index.keySet())
                .concatMap(keyId -> forecastService.forecast(keyId, QuotaWindow.DAY)
                        .onErrorResume(e -> {
                            log.debug("预测告警读取失败，跳过: keyId={}, error={}", keyId, e.toString());
                            return Mono.just(new QuotaForecastResponse(List.of(), "FORECAST_ERROR"));
                        })
                        .flatMapMany(response -> Flux.fromIterable(response.items()))
                        .filter(item -> shouldEmitForecast(item, now, properties.getForecastHorizonHours()))
                        .concatMap(item -> emitter.emitForecast(
                                item.apiKeyId(), item.window(), forecastDescription(item),
                                forecastDedupKey(item, now)).thenReturn(1)))
                .reduce(0, Integer::sum)
                .doOnNext(count -> {
                    if (count > 0) {
                        log.info("配额触顶预测告警落库 {} 条", count);
                    }
                });
    }

    /**
     * 预测告警触发判定（QA-3，公开纯函数便于单测）。
     *
     * <p>只对 DAY/MONTH 窗口；reason 为空（正常预测）、confidence ≥ MEDIUM
     * （HIGH/MEDIUM）、exhaustedAt 非空且距 now ≤ horizon 时触发。</p>
     */
    public static boolean shouldEmitForecast(final QuotaForecastItem item,
                                             final LocalDateTime now, final int horizonHours) {
        if (item == null || item.reason() != null || item.exhaustedAt() == null) {
            return false;
        }
        if (!"DAY".equals(item.window()) && !"MONTH".equals(item.window())) {
            return false;
        }
        if (!"HIGH".equals(item.confidence()) && !"MEDIUM".equals(item.confidence())) {
            return false;
        }
        return !item.exhaustedAt().isAfter(now.plusHours(horizonHours));
    }

    /** 预测告警 dedupKey：{@code quota:forecast:{targetId}:{window}:{yyyyMMdd}}（每对象每窗口每天一条，§5）。 */
    static String forecastDedupKey(final QuotaForecastItem item, final LocalDateTime now) {
        return String.join(":", "quota", "forecast", item.apiKeyId(),
                item.window().toLowerCase(Locale.ROOT),
                now.toLocalDate().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE));
    }

    /** 预测告警 description（面向运维，中文）。 */
    static String forecastDescription(final QuotaForecastItem item) {
        final String time = item.exhaustedAt() == null ? ""
                : item.exhaustedAt().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
        return String.format("API Key「%s」的 %s 窗口 %s 配额预计将于 %s 耗尽"
                        + "（当前消耗速率 %.1f/分钟，已用 %d）",
                item.apiKeyId(), item.window(),
                "TOKENS".equals(item.metric()) ? "Token" : "请求",
                time, item.burnRatePerMinute(), item.used());
    }

    /** 密钥目标：tenant 取 Key 绑定租户（显式维度重载，跨线程不丢租户）。 */
    private void collectApiKeyTargets(final List<QuotaAlertTarget> targets) {
        final Map<String, ApiKey> cache = apiKeyService.getApiKeyCache();
        final Map<String, String> index = apiKeyService.getKeyIdIndex();
        for (final String keyId : index.keySet()) {
            try {
                final ApiKey apiKey = cache.get(index.get(keyId));
                if (apiKey == null) {
                    continue;
                }
                final Optional<QuotaEnforcementService.ApiKeyQuotaView> view =
                        enforcementService.readApiKeyQuota(keyId);
                if (view.isEmpty()) {
                    continue;
                }
                final String tenant = view.get().tenantId() == null
                        ? DEFAULT_TENANT : view.get().tenantId();
                final QuotaDimension dimension = QuotaDimension.ofApiKey(keyId, tenant);
                targets.add(new QuotaAlertTarget(dimension, T_API_KEY, keyId,
                        view.get().limits(), apiKey.getQuotaAlertThreshold()));
            } catch (RuntimeException e) {
                log.warn("收集密钥配额告警目标失败，跳过: keyId={}, error={}", keyId, e.toString());
            }
        }
    }

    /** 虚拟模型目标：首版只扫 default 租户的池（后台无上下文，§7-8）。 */
    private void collectVirtualModelTargets(final List<QuotaAlertTarget> targets) {
        for (final PoolDefinition pool : poolSelector.getAllPools()) {
            try {
                if (!pool.isEnabled() || pool.getPoolName() == null || pool.getPoolName().isBlank()) {
                    continue;
                }
                final String poolName = pool.getPoolName();
                final QuotaDimension dimension =
                        QuotaDimension.ofGroupAndModel(poolName, "", DEFAULT_TENANT);
                targets.add(new QuotaAlertTarget(dimension, T_VIRTUAL_MODEL, poolName,
                        pool.toQuotaLimitSet(), pool.getQuotaAlertThreshold()));
            } catch (RuntimeException e) {
                log.warn("收集虚拟模型配额告警目标失败，跳过: pool={}, error={}",
                        pool.getPoolName(), e.toString());
            }
        }
    }

    /** 厂商模型目标：模型名全局唯一，tenant 取 default。 */
    private void collectModelTargets(final List<QuotaAlertTarget> targets) {
        for (final ModelQuotaDTO dto : modelQuotaService.listAll()) {
            try {
                final String modelName = dto.getModelName();
                if (modelName == null || modelName.isBlank()) {
                    continue;
                }
                final QuotaLimitSet limits = modelQuotaService.resolveQuotaLimit(modelName);
                if (limits == null) {
                    continue;
                }
                final QuotaDimension dimension = QuotaDimension.ofModel(modelName, DEFAULT_TENANT);
                final double threshold = dto.getQuotaAlertThreshold() == null
                        ? 0.8d : dto.getQuotaAlertThreshold();
                targets.add(new QuotaAlertTarget(dimension, T_MODEL, modelName, limits, threshold));
            } catch (RuntimeException e) {
                log.warn("收集厂商模型配额告警目标失败，跳过: model={}, error={}",
                        dto.getModelName(), e.toString());
            }
        }
    }

    /**
     * dedupKey = {@code quota:{targetType}:{tenant}:{targetId}:{window}:{metric}}（§4.3 v1.2）。
     *
     * <p>tenant 取自 signal（源于维度）：API_KEY 是 Key 绑定租户、VIRTUAL_MODEL/MODEL 首版
     * 固定 default（后台无上下文，§7-8）。做成公开纯函数便于单测断言格式与租户段。</p>
     */
    public static String dedupKeyOf(final QuotaAlertSignal signal) {
        return String.join(":",
                "quota",
                signal.targetType(),
                signal.tenant() == null || signal.tenant().isBlank() ? DEFAULT_TENANT : signal.tenant(),
                signal.targetId(),
                signal.window().toLowerCase(Locale.ROOT),
                signal.metric().toLowerCase(Locale.ROOT));
    }
}
