/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;

/**
 * AI 助手配置热改广播（assistant 独立域，不复用节降域的 SavingsConfigChangeBus）。
 *
 * <p>走 {@link ClusterEventBus} 独立 channel {@code assistant.config.changed}，
 * payload 为 {@code {"key":...,"value":...}}。多副本以 Redis 为事实源，广播仅加速；
 * 丢失由读取侧 TTL ≤1s 兜底拉取纠正。单副本无广播时本地 set 已即时生效。</p>
 *
 * <p><b>不回显凭证</b>：第三方 key 只走环境变量，永不进入本总线载荷。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public final class AssistantConfigChangeBus {

    /** assistant 配置变更逻辑通道名。 */
    public static final String CHANNEL = "assistant.config.changed";

    private final ClusterEventBus bus;
    private final ObjectMapper mapper;
    private final AssistantConfigService configService;

    public AssistantConfigChangeBus(final ClusterEventBus bus,
                                    final ObjectMapper mapper,
                                    final AssistantConfigService configService) {
        this.bus = bus;
        this.mapper = mapper;
        this.configService = configService;
    }

    /** 广播配置变更（发布失败由 bus 降级为 no-op，不抛）。 */
    public void publish(final String fullKey, final Object value) {
        try {
            bus.publish(CHANNEL, mapper.writeValueAsString(java.util.Map.of(
                    "key", fullKey, "value", String.valueOf(value))));
        } catch (final Exception e) {
            log.warn("AI 助手配置变更广播失败（本机已生效，其余副本靠拉取兜底）: key={}", fullKey, e);
        }
    }

    /** 订阅其它副本变更，刷新本地缓存条目。 */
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
                        configService.refreshFromRemote(key, valueNode.asText());
                    } catch (final Exception e) {
                        log.warn("解析 AI 助手配置变更事件失败，忽略: payload={}", event.payload(), e);
                    }
                },
                error -> log.warn("AI 助手配置变更订阅异常: {}", error.toString()));
    }
}
