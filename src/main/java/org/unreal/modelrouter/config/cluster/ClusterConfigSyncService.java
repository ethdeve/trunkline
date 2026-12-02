package org.unreal.modelrouter.config.cluster;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.config.SecurityConfigurationManager;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;
import org.unreal.modelrouter.config.core.ServiceInstanceManager;
import org.unreal.modelrouter.persistence.store.ConfigKeys;
import org.unreal.modelrouter.persistence.store.ConfigVersionAllocator;
import org.unreal.modelrouter.persistence.store.StoreManager;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import org.unreal.modelrouter.router.pool.PoolSelector;
import reactor.core.Disposable;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 跨副本配置同步（P19，移植上游 #1132 的 ClusterConfigSyncService）。
 *
 * <p><b>要解决的问题</b>：配置写入共享库后，只有写入的那个副本刷新自己的运行时状态，
 * 其它副本继续按内存里的旧路由表工作——管理面看到新配置，流量走旧配置，
 * 表现为「改了不生效，重启才生效」（实测 T4）。</p>
 *
 * <p><b>机制</b>：每个副本记录各版本线「本副本已应用的版本号」，1s tick 按配置间隔
 * 检查版本是否变大，变大即刷新；写入方在事务提交后广播 {@code config.changed} 事件，
 * 订阅方立即触发同一次检查（事件加速）。事件丢失只退化为轮询，不会漏更新。</p>
 *
 * <p><b>与本仓上游移植的差异</b>：</p>
 * <ol>
 *   <li>信号源：主配置/API Key 从计数器表 {@code config_version_counter} 读（方案 A），
 *       快照 max 作 fallback（计数器表未建/未注入时）；</li>
 *   <li>store key：主配置 = {@code trunkline-config}（上游 model-router-config）；</li>
 *   <li>版本线扩展：除主配置/API Key 两条外，新增池（pool_definitions）、
 *       熔断（instance_circuit_breaker）、限速（instance_rate_limit）三条——上游只覆盖两条，
 *       这三类不挂进轮询就没有兜底（方案 4.2 覆盖边界）；</li>
 *   <li>安全配置版本线（security-config，Trunkline 扩展）：JWT 配置/脱敏规则/API Key
 *       整体快照由 SecurityConfigurationManager 写入独立版本线，版本前进触发
 *       {@code reloadRuntimeFromSharedStore()} 刷新本副本 SecurityProperties。</li>
 * </ol>
 *
 * @author JAiRouter Team（上游）
 * @modified Trunkline Team（P19 移植与扩展）
 */
@Slf4j
@Component
public class ClusterConfigSyncService {

    /** API Key 配置在存储里的 key（与 ApiKeyConfigManager 内部常量同值）。 */
    static final String API_KEY_STORE_KEY = "security.api-keys";

    /** 安全配置（JWT/脱敏/API Key 整体快照）的 store key（与 SecurityConfigurationManager 内部常量同值）。 */
    static final String SECURITY_CONFIG_STORE_KEY = "security-config";

    /** 配置变更事件的逻辑通道名。 */
    public static final String CONFIG_CHANGED_CHANNEL = "config.changed";

    /** 「尚未建立基线」的哨兵值。 */
    private static final int UNINITIALIZED = -1;

    /** 调度 tick 间隔（毫秒）：固定值，实际同步频率由配置的轮询间隔决定。 */
    private static final long TICK_INTERVAL_MS = 1_000L;

    private final StoreManager storeManager;
    private final ObjectProvider<ConfigVersionAllocator> allocatorProvider;
    private final ObjectProvider<ModelServiceRegistry> registryProvider;
    private final ObjectProvider<ApiKeyService> apiKeyServiceProvider;
    private final ObjectProvider<PoolSelector> poolSelectorProvider;
    private final ObjectProvider<ServiceInstanceManager> instanceManagerProvider;
    private final ObjectProvider<SecurityConfigurationManager> securityManagerProvider;
    private final ClusterEventBus clusterEventBus;
    private final ClusterConfigSyncProperties properties;

    private final AtomicInteger appliedConfigVersion = new AtomicInteger(UNINITIALIZED);
    private final AtomicInteger appliedApiKeyVersion = new AtomicInteger(UNINITIALIZED);
    private final AtomicInteger appliedPoolVersion = new AtomicInteger(UNINITIALIZED);
    private final AtomicInteger appliedCircuitBreakerVersion = new AtomicInteger(UNINITIALIZED);
    private final AtomicInteger appliedRateLimitVersion = new AtomicInteger(UNINITIALIZED);
    private final AtomicInteger appliedSecurityConfigVersion = new AtomicInteger(UNINITIALIZED);

    private volatile Disposable eventSubscription;
    private volatile long lastSyncAt = 0L;

    public ClusterConfigSyncService(final StoreManager storeManager,
                                    final ObjectProvider<ConfigVersionAllocator> allocatorProvider,
                                    final ObjectProvider<ModelServiceRegistry> registryProvider,
                                    final ObjectProvider<ApiKeyService> apiKeyServiceProvider,
                                    final ObjectProvider<PoolSelector> poolSelectorProvider,
                                    final ObjectProvider<ServiceInstanceManager> instanceManagerProvider,
                                    final ObjectProvider<SecurityConfigurationManager> securityManagerProvider,
                                    final ClusterEventBus clusterEventBus,
                                    final ClusterConfigSyncProperties properties) {
        this.storeManager = storeManager;
        this.allocatorProvider = allocatorProvider;
        this.registryProvider = registryProvider;
        this.apiKeyServiceProvider = apiKeyServiceProvider;
        this.poolSelectorProvider = poolSelectorProvider;
        this.instanceManagerProvider = instanceManagerProvider;
        this.securityManagerProvider = securityManagerProvider;
        this.clusterEventBus = clusterEventBus;
        this.properties = properties;
    }

    @PostConstruct
    public void subscribeClusterEvents() {
        eventSubscription = clusterEventBus.subscribe(CONFIG_CHANGED_CHANNEL)
                .subscribe(event -> {
                    if (!properties.isEnabled() || !properties.isEventBusEnabled()) {
                        return;
                    }
                    log.info("收到其它副本的配置变更事件（来源 {}），立即检查版本", event.sourceInstance());
                    forceSyncNow();
                }, error -> log.warn("集群配置事件订阅异常，退化为轮询：{}", error.getMessage()));
        log.info("集群配置同步已启用：轮询间隔 {} ms，事件加速={}，事件总线跨副本={}",
                properties.effectivePollIntervalMs(), properties.isEventBusEnabled(), clusterEventBus.isClusterWide());
    }

    @PreDestroy
    public void unsubscribeClusterEvents() {
        final Disposable subscription = eventSubscription;
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
    }

    @Scheduled(fixedDelay = TICK_INTERVAL_MS,
            initialDelayString = "${trunkline.cluster.config-sync.initial-delay-ms:30000}")
    public void tick() {
        if (!properties.isEnabled()) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now - lastSyncAt < properties.effectivePollIntervalMs()) {
            return;
        }
        lastSyncAt = now;
        forceSyncNow();
    }

    /** 立即执行一次版本检查（不受轮询间隔节流），有变化就刷新本副本。 */
    public void forceSyncNow() {
        syncConfig();
        syncApiKeys();
        syncPools();
        syncCircuitBreakers();
        syncRateLimits();
        syncSecurityConfigs();
    }

    /** 主配置：版本变大 → 全量重建路由表。 */
    private void syncConfig() {
        final int latest = latestVersion(ConfigKeys.CURRENT_CONFIG_KEY);
        if (latest < 0) {
            return;
        }
        final int applied = appliedConfigVersion.get();
        if (applied != UNINITIALIZED && latest <= applied) {
            return;
        }
        final ModelServiceRegistry registry = registryProvider.getIfAvailable();
        if (registry == null) {
            log.debug("集群配置同步：主配置版本 {} → {}，registry 未就绪，下周期重试", applied, latest);
            return;
        }
        try {
            registry.refreshFromMergedConfig();
            appliedConfigVersion.set(latest);
            logConfigApplied(applied, latest);
        } catch (RuntimeException e) {
            log.warn("按新版本刷新主配置失败（{} → {}），下周期重试：{}", applied, latest, e.getMessage());
        }
    }

    /** API Key：独立版本线，避免只改 Key 也重建整份路由表。 */
    private void syncApiKeys() {
        final int latest = latestVersion(API_KEY_STORE_KEY);
        if (latest < 0) {
            return;
        }
        final int applied = appliedApiKeyVersion.get();
        if (applied != UNINITIALIZED && latest <= applied) {
            return;
        }
        final ApiKeyService apiKeyService = apiKeyServiceProvider.getIfAvailable();
        if (apiKeyService == null) {
            log.debug("集群配置同步：API Key 版本 {} → {}，服务未就绪，下周期重试", applied, latest);
            return;
        }
        try {
            apiKeyService.refreshCacheFromSharedStore();
            appliedApiKeyVersion.set(latest);
            logApiKeyApplied(applied, latest);
        } catch (RuntimeException e) {
            log.warn("按新版本刷新 API Key 缓存失败（{} → {}），下周期重试：{}", applied, latest, e.getMessage());
        }
    }

    /** 池：后台线程无 TenantContext，失效全部租户桶让读路径惰性回填（#9）。 */
    private void syncPools() {
        final int latest = latestVersion("pool_definitions");
        if (latest < 0) {
            return;
        }
        final int applied = appliedPoolVersion.get();
        if (applied != UNINITIALIZED && latest <= applied) {
            return;
        }
        final PoolSelector selector = poolSelectorProvider.getIfAvailable();
        if (selector == null) {
            return;
        }
        try {
            selector.invalidateAllTenants();
            appliedPoolVersion.set(latest);
            logPoolApplied(applied, latest);
        } catch (RuntimeException e) {
            log.warn("刷新资源池失败（{} → {}），下周期重试：{}", applied, latest, e.getMessage());
        }
    }

    /** 熔断：重扫独立表注入运行时管理器。 */
    private void syncCircuitBreakers() {
        final int latest = latestVersion("instance_circuit_breaker");
        if (latest < 0) {
            return;
        }
        final int applied = appliedCircuitBreakerVersion.get();
        if (applied != UNINITIALIZED && latest <= applied) {
            return;
        }
        final ServiceInstanceManager manager = instanceManagerProvider.getIfAvailable();
        if (manager == null) {
            return;
        }
        try {
            manager.loadCircuitBreakerConfigsIntoManager();
            appliedCircuitBreakerVersion.set(latest);
            logCircuitBreakerApplied(applied, latest);
        } catch (RuntimeException e) {
            log.warn("刷新熔断配置失败（{} → {}），下周期重试：{}", applied, latest, e.getMessage());
        }
    }

    /** 限速：重扫独立表注入运行时限流桶（F7 跨副本侧）。 */
    private void syncRateLimits() {
        final int latest = latestVersion("instance_rate_limit");
        if (latest < 0) {
            return;
        }
        final int applied = appliedRateLimitVersion.get();
        if (applied != UNINITIALIZED && latest <= applied) {
            return;
        }
        final ServiceInstanceManager manager = instanceManagerProvider.getIfAvailable();
        if (manager == null) {
            return;
        }
        try {
            manager.loadRateLimitConfigsIntoManager();
            appliedRateLimitVersion.set(latest);
            logRateLimitApplied(applied, latest);
        } catch (RuntimeException e) {
            log.warn("刷新限速配置失败（{} → {}），下周期重试：{}", applied, latest, e.getMessage());
        }
    }

    /**
     * 安全配置：JWT/脱敏/API Key 整体快照版本前进 → 从共享库重载运行时
     * SecurityProperties（与写入副本 reloadConfiguration 行为一致）。
     */
    private void syncSecurityConfigs() {
        final int latest = latestVersion(SECURITY_CONFIG_STORE_KEY);
        if (latest < 0) {
            return;
        }
        final int applied = appliedSecurityConfigVersion.get();
        if (applied != UNINITIALIZED && latest <= applied) {
            return;
        }
        final SecurityConfigurationManager manager = securityManagerProvider.getIfAvailable();
        if (manager == null) {
            log.debug("集群配置同步：安全配置版本 {} → {}，管理器未就绪，下周期重试", applied, latest);
            return;
        }
        try {
            manager.reloadRuntimeFromSharedStore();
            appliedSecurityConfigVersion.set(latest);
            logSecurityConfigApplied(applied, latest);
        } catch (RuntimeException e) {
            log.warn("刷新安全配置失败（{} → {}），下周期重试：{}", applied, latest, e.getMessage());
        }
    }

    /**
     * 各版本线的应用日志：基线首轮（applied == UNINITIALIZED）也执行刷新（冷启动收敛），
     * 日志文案区分「建立基线并刷新」与「检测到其它副本变更」两种情形。
     *
     * <p><b>为什么基线不能只记不刷（多副本联测实测教训）</b>：本副本启动时读取的本地视图
     * 可能早于基线版本对应的写入——两进程启动间隙另一副本写入了配置（如池），本副本启动
     * 时加载到的是旧值（甚至空桶），首轮 tick 建立基线时版本已「最新」，按「无变化不刷新」
     * 语义会长期停留在过期视图，直到下一次写入才收敛。</p>
     */
    private void logConfigApplied(final int applied, final int latest) {
        if (applied == UNINITIALIZED) {
            log.info("集群配置同步：主配置基线 {} 已确立，本副本路由表已刷新", latest);
        } else {
            log.info("检测到其它副本修改了主配置，本副本路由表已刷新：{} → {}", applied, latest);
        }
    }

    private void logApiKeyApplied(final int applied, final int latest) {
        if (applied == UNINITIALIZED) {
            log.info("集群配置同步：API Key 基线 {} 已确立，本副本缓存已刷新", latest);
        } else {
            log.info("检测到其它副本修改了 API Key，本副本缓存已刷新：{} → {}", applied, latest);
        }
    }

    private void logPoolApplied(final int applied, final int latest) {
        if (applied == UNINITIALIZED) {
            log.info("集群配置同步：池基线 {} 已确立，本副本租户桶已失效待回填", latest);
        } else {
            log.info("检测到其它副本修改了资源池，本副本租户桶已失效：{} → {}", applied, latest);
        }
    }

    private void logCircuitBreakerApplied(final int applied, final int latest) {
        if (applied == UNINITIALIZED) {
            log.info("集群配置同步：熔断基线 {} 已确立，本副本已重载", latest);
        } else {
            log.info("检测到其它副本修改了熔断配置，本副本已重载：{} → {}", applied, latest);
        }
    }

    private void logRateLimitApplied(final int applied, final int latest) {
        if (applied == UNINITIALIZED) {
            log.info("集群配置同步：限速基线 {} 已确立，本副本已重载", latest);
        } else {
            log.info("检测到其它副本修改了限速配置，本副本已重载：{} → {}", applied, latest);
        }
    }

    private void logSecurityConfigApplied(final int applied, final int latest) {
        if (applied == UNINITIALIZED) {
            log.info("集群配置同步：安全配置基线 {} 已确立，本副本运行时已重载", latest);
        } else {
            log.info("检测到其它副本修改了安全配置，本副本运行时已重载：{} → {}", applied, latest);
        }
    }

    /**
     * 读取某条版本线的当前版本：计数器表优先（方案 A），快照 max fallback。
     *
     * @return 当前版本；无版本时 0；读取失败 -1（本周期跳过，不误判为变更）
     */
    private int latestVersion(final String key) {
        try {
            final ConfigVersionAllocator allocator = allocatorProvider.getIfAvailable();
            if (allocator != null) {
                final int counter = allocator.currentVersion(key);
                if (counter > 0) {
                    return counter;
                }
            }
            // fallback：存量库未初始化计数器 / 熔断限速走表内 version 列前的快照查询
            final List<Integer> versions = storeManager.getConfigVersions(key);
            return versions == null || versions.isEmpty()
                    ? 0 : versions.stream().mapToInt(Integer::intValue).max().orElse(0);
        } catch (RuntimeException e) {
            log.debug("读取配置版本失败（key={}），本周期跳过：{}", key, e.getMessage());
            return -1;
        }
    }

    public int getAppliedConfigVersion() {
        return appliedConfigVersion.get();
    }

    public int getAppliedApiKeyVersion() {
        return appliedApiKeyVersion.get();
    }

    public int getAppliedSecurityConfigVersion() {
        return appliedSecurityConfigVersion.get();
    }

    /** 强制下一轮重新建立基线（供配置回滚等场景调用）。 */
    public void resetBaseline() {
        appliedConfigVersion.set(UNINITIALIZED);
        appliedApiKeyVersion.set(UNINITIALIZED);
        appliedPoolVersion.set(UNINITIALIZED);
        appliedCircuitBreakerVersion.set(UNINITIALIZED);
        appliedRateLimitVersion.set(UNINITIALIZED);
        appliedSecurityConfigVersion.set(UNINITIALIZED);
    }
}
