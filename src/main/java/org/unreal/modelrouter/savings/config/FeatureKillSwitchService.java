package org.unreal.modelrouter.savings.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.ConfigKey;

/**
 * 功能级 kill switch（C0.1 / T4.11 接用）。
 *
 * <p>封装 A 类三档状态 {@code LIVE / HUMAN_ONLY / HALTED} 的读写，
 * 复用 {@link SavingsConfigService} 的 A 类分流与 {@link SavingsConfigChangeBus} 广播，
 * <b>不自建 Redis 通道</b>（避免两套 pub/sub）。T4.11 在请求入口只接用本服务。</p>
 *
 * <p><b>默认值两层</b>：yml 静态默认 LIVE（基线冻结，不影响灰度流量）；
 * 运行时完全读不到时 fail-safe = HUMAN_ONLY（不静默当 LIVE，也不误用 HALTED）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class FeatureKillSwitchService {

    /** 功能级状态三档。 */
    public enum FeatureState {
        /** 全自动执行。 */
        LIVE,
        /** 仅人工触发，自动路径降级但不阻断。 */
        HUMAN_ONLY,
        /** 完全停用。 */
        HALTED
    }

    /** 运行时读不到时的安全降级档位。 */
    public static final FeatureState FAIL_SAFE = FeatureState.HUMAN_ONLY;

    private final SavingsConfigService configService;
    private final SavingsConfigChangeBus changeBus;

    public FeatureKillSwitchService(final SavingsConfigService configService,
                                    final SavingsConfigChangeBus changeBus) {
        this.configService = configService;
        this.changeBus = changeBus;
    }

    /** 读取当前功能状态；读不到回落 {@link #FAIL_SAFE}。 */
    public FeatureState getState() {
        try {
            final String raw = configService.getEnum(SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey());
            if (raw == null || raw.isBlank()) {
                return FAIL_SAFE;
            }
            return FeatureState.valueOf(raw.trim().toUpperCase());
        } catch (final IllegalArgumentException e) {
            log.warn("未知 kill-switch 状态，回落 {}", FAIL_SAFE, e);
            return FAIL_SAFE;
        }
    }

    /** 写入功能状态（多副本未启用集群事件时由 configService 抛 409 对应异常）。 */
    public void setState(final FeatureState state) {
        if (state == null) {
            throw new IllegalArgumentException("状态不能为空");
        }
        configService.set(SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey(), state.name());
        changeBus.publish(SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey(), state.name());
    }

    /** 判定自动路径是否放行：只有 LIVE 放行。 */
    public boolean isAutomaticAllowed() {
        return getState() == FeatureState.LIVE;
    }

    /** 供 C0.2 GET 展示用：当前档位是否来自 fail-safe（读不到）。 */
    public boolean isFailSafeActive() {
        final String raw = configService.getEnum(SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey());
        return raw == null || raw.isBlank();
    }

    /** 键元信息（供 C0.2 判断 tier）。 */
    public ConfigKey configKey() {
        return SavingsConfigKeys.KILL_SWITCH_FEATURE;
    }
}
