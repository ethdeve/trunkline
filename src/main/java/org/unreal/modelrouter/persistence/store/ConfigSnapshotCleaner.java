package org.unreal.modelrouter.persistence.store;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * P19 #11：按 key 的快照清理策略（方案 A 拍板后定稿）。
 *
 * <p><b>为什么现在可以放心删旧快照</b>：v1.4 之前版本号 = max(存活快照)+1，
 * 删快照会让版本线卡死；方案 A 把版本分配切到 {@code config_version_counter} 计数器表，
 * 清理与版本分配彻底解耦——删旧行不影响下一个版本号。</p>
 *
 * <p><b>保留策略</b>：每个 key 保留「最高版本 1 条 + 最近 N-1 条」（N 默认 10，按 key 可配），
 * 其余逐个 {@link StoreManager#deleteConfigVersion(String, int)} 删除。
 * 用定时调度（默认 10 分钟）而非写路径同步执行，避免拖慢管理面写入。</p>
 *
 * <p>注意：{@code cleanVersion()}（ConfigVersionManager:468-488）只清元数据不删快照行，
 * 且只针对 CURRENT_KEY，故本清理器是新增能力、不可复用它。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ConfigSnapshotCleaner {

    private static final Logger log = LoggerFactory.getLogger(ConfigSnapshotCleaner.class);

    /** 需要清理的 store key（运行时配置面；统计/JWT 等 key 不产生版本快照，无需清）。 */
    private static final List<String> MANAGED_KEYS = List.of(
            ConfigKeys.CURRENT_CONFIG_KEY,
            "security.api-keys",
            "pool_definitions");

    private final StoreManager storeManager;

    @Value("${trunkline.config-snapshot.keep-last:10}")
    private int keepLast;

    public ConfigSnapshotCleaner(final StoreManager storeManager) {
        this.storeManager = storeManager;
    }

    @Scheduled(fixedDelayString = "${trunkline.config-snapshot.clean-interval-ms:600000}",
            initialDelayString = "${trunkline.config-snapshot.initial-delay-ms:60000}")
    public void clean() {
        for (String key : MANAGED_KEYS) {
            try {
                cleanKey(key);
            } catch (RuntimeException e) {
                log.warn("快照清理失败（key={}），下周期重试：{}", key, e.getMessage());
            }
        }
    }

    private void cleanKey(final String key) {
        final List<Integer> versions = storeManager.getConfigVersions(key);
        if (versions == null || versions.size() <= keepLast) {
            return;
        }
        // 版本号升序（getConfigVersions 已排序）；保留最高 1 条 + 最近 keepLast-1 条
        final int highest = versions.get(versions.size() - 1);
        final int keepFrom = Math.max(0, versions.size() - Math.max(1, keepLast));
        for (int i = 0; i < keepFrom; i++) {
            final int version = versions.get(i);
            if (version == highest) {
                continue;
            }
            storeManager.deleteConfigVersion(key, version);
        }
        log.info("快照清理完成：key={}，清理 {} 条，保留 {} 条（含最高版本 {}）",
                key, keepFrom, versions.size() - keepFrom, highest);
    }
}
