package org.unreal.modelrouter.config.cluster;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 集群配置同步配置（{@code trunkline.cluster.config-sync.*}，P19 移植 #1132）。
 *
 * <p><b>轮询是正确性底线，事件是加速</b>：版本计数器是唯一权威来源，轮询它不需要任何额外设施，
 * Redis 不可用时行为不变；{@code eventBusEnabled} 让写入方在提交后广播一条事件，
 * 订阅方立即触发一次检查，把「最长一个轮询周期」压到「一次网络往返」。</p>
 *
 * @author JAiRouter Team（上游）
 * @modified Trunkline Team（前缀迁移）
 */
@Data
@Component
@ConfigurationProperties(prefix = "trunkline.cluster.config-sync")
public class ClusterConfigSyncProperties {

    private static final long MIN_POLL_INTERVAL_MS = 1_000L;
    private static final long MAX_POLL_INTERVAL_MS = 600_000L;

    /** 默认轮询间隔（毫秒），与共享态检查的 5 秒量级一致。 */
    public static final long DEFAULT_POLL_INTERVAL_MS = 5_000L;

    /** 是否启用跨副本配置同步（默认 true；单副本下只是每 5 秒比较整数，开销可忽略）。 */
    private boolean enabled = true;

    /** 轮询间隔（毫秒），钳制在 1,000 ~ 600,000。 */
    private long pollIntervalMs = DEFAULT_POLL_INTERVAL_MS;

    /** 是否使用集群事件总线做即时通知（默认 true；events.enabled=false 时订阅为空流，无效果）。 */
    private boolean eventBusEnabled = true;

    public final long effectivePollIntervalMs() {
        return Math.max(MIN_POLL_INTERVAL_MS, Math.min(pollIntervalMs, MAX_POLL_INTERVAL_MS));
    }
}
