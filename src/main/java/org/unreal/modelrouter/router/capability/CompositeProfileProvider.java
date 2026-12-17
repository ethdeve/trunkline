/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;
import org.unreal.modelrouter.persistence.jpa.repository.ModelCapabilityProfileRepository;
import reactor.core.Disposable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 画像聚合 Provider（唯一 SPI bean，v2.1 方案①）：DB 事实源 + 内置种子兜底。
 *
 * <p>{@code @Component + @Primary} 无条件注册；OSS 默认 provider 经
 * {@code @ConditionalOnMissingBean} 自动退位。DB 正常时只用 DB 行；DB 全空或异常时才回落
 * 内置种子。合并按 canonicalId 去重（同 id 取 sourcePriority 最高），保证 filter() 无
 * sourcePriority 逻辑时也不会看到双份。订阅/dispose 放在本真 bean 上（DbProvider 非 bean）。</p>
 *
 * @author Trunkline Team
 */
@Component
@Primary
public class CompositeProfileProvider implements ModelCapabilityProfileProvider {

    /** 广播频道：与其它副本的画像失效通知。 */
    public static final String CHANNEL = "capability-profiles-changed";

    private static final Logger logger = LoggerFactory.getLogger(CompositeProfileProvider.class);
    private static final int RANK_UNKNOWN = 0;
    private static final int RANK_LOW = 1;
    private static final int RANK_MID = 2;
    private static final int RANK_HIGH = 3;

    private final DbProfileProvider dbProvider;
    private final BuiltinProfileSeedProvider seedProvider;
    private final ClusterEventBus clusterEventBus;
    private volatile Disposable eventSubscription;

    public CompositeProfileProvider(final ObjectMapper objectMapper,
                                    final ModelCapabilityProfileRepository repository,
                                    final ClusterEventBus clusterEventBus) {
        this.dbProvider = new DbProfileProvider(repository, objectMapper);
        this.seedProvider = new BuiltinProfileSeedProvider(objectMapper);
        this.clusterEventBus = clusterEventBus;
    }

    @PostConstruct
    public void subscribeClusterEvents() {
        eventSubscription = clusterEventBus.subscribe(CHANNEL)
                .subscribe(event -> dbProvider.clearSnapshot(),
                        error -> logger.warn("画像广播订阅异常，退化为 30s TTL：{}", error.getMessage()));
    }

    @PreDestroy
    public void unsubscribeClusterEvents() {
        final Disposable subscription = eventSubscription;
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
    }

    @Override
    public List<ModelCapabilityProfile> load() {
        final List<ModelCapabilityProfile> db = dbProvider.load();
        if (db != null && !db.isEmpty()) {
            return dedupe(db);
        }
        // v1.8 收窄：只有 DB 访问异常才回落内置种子；DB 正常但空（运营合法清空/全部软删）
        // 必须返回空列表，否则软删画像会静默复活。种子补种由 ApplicationRunner 完成。
        if (!dbProvider.isLastLoadFailed()) {
            return List.of();
        }
        final List<ModelCapabilityProfile> seed = seedProvider.load();
        return seed == null ? List.of() : dedupe(seed);
    }

    @Override
    public String name() {
        return "composite-db-builtin";
    }

    /** 内置种子（供 seeder 幂等补种；非 bean 成员由 Composite 持有）。 */
    public List<ModelCapabilityProfile> builtinProfiles() {
        return seedProvider.load();
    }

    /** 供管理端写路径清本副本快照。 */
    public void clearDbSnapshot() {
        dbProvider.clearSnapshot();
    }

    /** 供管理端写路径在事务提交后广播其它副本失效。 */
    public void publishChanged() {
        clusterEventBus.publish(CHANNEL, "changed");
    }

    /** 按 canonicalId 去重：同 id 取 source 优先级最高的一条。 */
    static List<ModelCapabilityProfile> dedupe(final List<ModelCapabilityProfile> source) {
        final Map<String, ModelCapabilityProfile> byId = new LinkedHashMap<>();
        for (ModelCapabilityProfile p : source) {
            if (p == null || p.getCanonicalId() == null) {
                continue;
            }
            final ModelCapabilityProfile existing = byId.get(p.getCanonicalId());
            if (existing == null || rank(p.getSource()) > rank(existing.getSource())) {
                byId.put(p.getCanonicalId(), p);
            }
        }
        final List<ModelCapabilityProfile> result = new ArrayList<>(byId.values());
        result.sort(Comparator.comparing(p -> p.getCanonicalId(), String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    private static int rank(final String source) {
        if (source == null) {
            return RANK_UNKNOWN;
        }
        return switch (source.toLowerCase()) {
            case ModelCapabilityProfile.SOURCE_PERSISTED -> 6;
            case ModelCapabilityProfile.SOURCE_PROBE -> 5;
            case ModelCapabilityProfile.SOURCE_AI -> 4;
            case ModelCapabilityProfile.SOURCE_RESOLVER -> 3;
            case ModelCapabilityProfile.SOURCE_SPI -> 2;
            case ModelCapabilityProfile.SOURCE_BUILTIN -> 1;
            default -> RANK_UNKNOWN;
        };
    }
}
