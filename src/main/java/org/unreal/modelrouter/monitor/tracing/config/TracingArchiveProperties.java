package org.unreal.modelrouter.monitor.tracing.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 异常链路归档配置（P9-4，上游 3.8.8 #1155 思路借鉴）。
 *
 * <p>只归档失败链路，普通链路仍只在内存滚动。归档表仅用于 7 天排障，
 * 不引入企业 archive/WORM 或哈希链语义。</p>
 *
 * @author Trunkline Team
 */
@Data
@Component
@ConfigurationProperties(prefix = "trunkline.tracing.archive")
public class TracingArchiveProperties {

    /** 是否启用归档；关闭后异常链路只保留在内存保留区。 */
    private boolean enabled = true;

    /** 归档保留天数，默认 7 天。 */
    private int retentionDays = 7;
}
