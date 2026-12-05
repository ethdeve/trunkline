package org.unreal.modelrouter.config.health;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 健康探针的运行时配置（P10，移植上游 JAiRouter 3.8.6）。
 *
 * <p>刻意做成可绑定的 properties 而不是散落的 {@code @Value}：就绪探针的依赖聚合开关
 * 需要能被环境变量覆盖（{@code TRUNKLINE_HEALTH_READINESS_INCLUDE_DEPENDENCIES}），
 * 且在本仓 {@code @ConfigurationPropertiesScan("org.unreal.modelrouter.config")} 覆盖范围内。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "trunkline.health")
public class HealthProbeProperties {

    /** 就绪探针相关开关。 */
    private Readiness readiness = new Readiness();

    @Data
    public static class Readiness {

        /**
         * 就绪探针是否聚合 {@code db} / {@code redis} 依赖。
         *
         * <p>默认关闭（与 3.8.6 之前的行为一致）。打开后依赖故障会让副本退出就绪集合，
         * 代价是依赖故障期间滚动发布会卡住 —— 所以只在「依赖故障必须摘流」的部署里开。</p>
         */
        private boolean includeDependencies = false;
    }
}
