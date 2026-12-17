package org.unreal.modelrouter.savings.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;

/**
 * 节降成本配置变更广播总线（C0.1）。
 *
 * <p><b>B 类走本 bus</b>：复用 {@link ClusterEventBus} 的独立 channel
 * {@code savings.config.changed}，payload 为 {@code {"key":...,"value":...}} JSON。
 * {@link ClusterEventBus.ClusterEvent} 只有 sourceInstance/payload 两字段，
 * 订阅端用 {@link ObjectMapper#readTree(String)} 解析。</p>
 *
 * <p><b>A 类不走本 bus 作为事实源</b>：Redis 才是 A 类事实源，广播仅作加速；
 * 本总线收 A 类消息时只刷新本地缓存条目，广播丢失由读取侧 TTL ≤1s 兜底拉取纠正。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public final class SavingsConfigChangeBus {

    /** 配置变更逻辑通道名。 */
    public static final String CHANNEL = "savings.config.changed";

    private final ClusterEventBus bus;
    private final ObjectMapper mapper;
    private final SavingsConfigService configService;

    public SavingsConfigChangeBus(final ClusterEventBus bus,
                                  final ObjectMapper mapper,
                                  final SavingsConfigService configService) {
        this.bus = bus;
        this.mapper = mapper;
        this.configService = configService;
    }

    /** 广播配置变更（发布失败由 ClusterEventBus 自己降级为 no-op，不抛）。 */
    public void publish(final String fullKey, final Object value) {
        try {
            final String payload = mapper.writeValueAsString(java.util.Map.of(
                    "key", fullKey, "value", String.valueOf(value)));
            bus.publish(CHANNEL, payload);
        } catch (final Exception e) {
            log.warn("节降成本配置变更广播失败（本机已生效，其余副本靠拉取兜底）: key={}", fullKey, e);
        }
    }

    /** 订阅其它副本的变更，刷新本地覆盖值。 */
    @PostConstruct
    public void subscribe() {
        bus.subscribe(CHANNEL).subscribe(
                event -> {
                    try {
                        final JsonNode node = mapper.readTree(event.payload());
                        final String key = node.path("key").asText(null);
                        final JsonNode valueNode = node.path("value");
                        if (key == null || key.isBlank() || valueNode.isMissingNode()) {
                            return;
                        }
                        final String value = valueNode.asText();
                        // 委托服务按 tier/部署形态路由：多副本 A 类写 dbBaseline（避免复活旧值），
                        // B 类/单副本写 override（V20 R7）。
                        configService.refreshFromRemote(key, value);
                    } catch (final Exception e) {
                        log.warn("解析节降成本配置变更事件失败，忽略: payload={}", event.payload(), e);
                    }
                },
                error -> log.warn("节降成本配置变更订阅异常: {}", error.toString()));
    }
}
