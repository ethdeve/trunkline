/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;
import org.unreal.modelrouter.persistence.jpa.repository.ScenarioTemplateRepository;
import reactor.core.Disposable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 场景模板聚合 Provider（唯一模板源 bean，v2.1）：DB 事实源 + 内置种子兜底。
 *
 * <p>独立频道、独立 TTL 快照；订阅/dispose 放在本真 bean 上（DbTemplateProvider 非 bean）。
 * 不存在 SPI 竞逐——模板本无企业扩展点。</p>
 *
 * @author Trunkline Team
 */
@Component
public class CompositeTemplateProvider {

    /** 广播频道。 */
    public static final String CHANNEL = "scenario-templates-changed";

    private static final Logger logger = LoggerFactory.getLogger(CompositeTemplateProvider.class);

    private final DbTemplateProvider dbProvider;
    private final BuiltinTemplateSeedProvider seedProvider;
    private final ClusterEventBus clusterEventBus;
    private volatile Disposable eventSubscription;

    public CompositeTemplateProvider(final ObjectMapper objectMapper,
                                     final ScenarioTemplateRepository repository,
                                     final ClusterEventBus clusterEventBus) {
        this.dbProvider = new DbTemplateProvider(repository, objectMapper);
        this.seedProvider = new BuiltinTemplateSeedProvider(objectMapper);
        this.clusterEventBus = clusterEventBus;
    }

    @PostConstruct
    public void subscribeClusterEvents() {
        eventSubscription = clusterEventBus.subscribe(CHANNEL)
                .subscribe(event -> dbProvider.clearSnapshot(),
                        error -> logger.warn("模板广播订阅异常，退化为 30s TTL：{}", error.getMessage()));
    }

    @PreDestroy
    public void unsubscribeClusterEvents() {
        final Disposable subscription = eventSubscription;
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
    }

    public List<ScenarioTemplate> list() {
        final List<ScenarioTemplate> db = dbProvider.load();
        if (db != null && !db.isEmpty()) {
            return dedupe(db);
        }
        if (!dbProvider.isLastLoadFailed()) {
            return List.of();
        }
        final List<ScenarioTemplate> seed = seedProvider.load();
        return seed == null ? List.of() : dedupe(seed);
    }

    /** 内置种子（供 seeder 幂等补种）。 */
    public List<ScenarioTemplate> builtinTemplates() {
        return seedProvider.load();
    }

    public void clearDbSnapshot() {
        dbProvider.clearSnapshot();
    }

    public void publishChanged() {
        clusterEventBus.publish(CHANNEL, "changed");
    }

    static List<ScenarioTemplate> dedupe(final List<ScenarioTemplate> source) {
        final Map<String, ScenarioTemplate> byId = new LinkedHashMap<>();
        for (ScenarioTemplate t : source) {
            if (t == null || t.getId() == null) {
                continue;
            }
            // 领域模型无 source 字段（v2.0 DTO 方案）；DB 正常时种子不入链，天然单源。
            // 同 id 双源仅在 DB 异常兜底测试桩中出现，保留先到者（DB 优先）。
            byId.putIfAbsent(t.getId(), t);
        }
        final List<ScenarioTemplate> result = new ArrayList<>(byId.values());
        result.sort(Comparator.comparing(ScenarioTemplate::getId, String.CASE_INSENSITIVE_ORDER));
        return result;
    }
}
