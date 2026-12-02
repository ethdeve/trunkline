package org.unreal.modelrouter.config.cluster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;

/**
 * P19 配置变更广播入口：统一在<b>事务提交后</b>发布 {@code config.changed} 集群事件。
 *
 * <p><b>为什么必须 afterCommit</b>：若在事务内同步 publish，接收副本立即 forceSyncNow()
 * 时会读到未提交数据（或旧数据），造成空刷新甚至并发中间态。挂在
 * {@link TransactionSynchronization#afterCommit()} 上可保证接收方读到的是已提交版本。</p>
 *
 * <p>无事务时（非 Spring 管理的裸调用/测试桩）退化为直接 publish——此时写入已由调用方自行保证可见。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ConfigChangePublisher {

    private static final Logger log = LoggerFactory.getLogger(ConfigChangePublisher.class);

    private final ClusterEventBus eventBus;

    public ConfigChangePublisher(final ClusterEventBus eventBus) {
        this.eventBus = eventBus;
    }

    /**
     * 广播配置变更信号（消息只携带变更信号，订阅方刷新一律从共享库读）。
     *
     * @param reason 变更来源（日志用，不进消息体）
     */
    public void publishConfigChanged(final String reason) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    doPublish(reason);
                }
            });
        } else {
            doPublish(reason);
        }
    }

    private void doPublish(final String reason) {
        eventBus.publish(ClusterConfigSyncService.CONFIG_CHANGED_CHANNEL, "config-changed");
        log.debug("已广播配置变更事件（来源 {}）", reason);
    }
}
