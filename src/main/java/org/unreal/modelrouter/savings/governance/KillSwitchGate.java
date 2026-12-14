/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.savings.config.FeatureKillSwitchService;

/**
 * H7 kill switch 请求入口门（T4.11 接用）——复用 C0.1 的 FeatureKillSwitchService.
 *
 * <p><b>本类不新建任何 Redis 通道</b>：状态读写统一走 C0.1 的 SavingsConfigService A 类分流
 * （Redis 事实源 / 本地 override）与 SavingsConfigChangeBus 广播（验收④）。三档语义：</p>
 * <ul>
 *   <li>LIVE：自动路径放行；</li>
 *   <li>HUMAN_ONLY：自动路径降级（不放行自动重写，但人工触发照常，不阻断请求）；</li>
 *   <li>HALTED：自动路径完全停用（detect-only 期不强制置此档，验收③）。</li>
 * </ul>
 *
 * <p>本门只判定"自动路径是否放行"，不直接拦 HTTP 请求——请求永远可达，只是不做自动降档，
 * 保证 kill switch 不会把线上流量打挂。状态传播 1s 内全实例生效由 C0.1 A 类本地缓存 TTL 保证
 * （验收①）。</p>
 *
 * <p><b>detect-only 声明（2026-12-14 评审标注）</b>：当前治理 Hook 处于 detect-only
 * 运行期——即使把状态切到 HALTED，本门也只改变配置值并记录审计/trace，<b>不会拦截任何
 * 请求或强制停用自动路径</b>（验收③：detect-only 期不强制置档）。对外口径必须表述为
 * 「开关状态已生效、拦截语义未启用」，不得宣称"HALTED 已阻断流量"。</p>
 *
 * @author Trunkline Team
 */
@Component
public class KillSwitchGate {

    private final FeatureKillSwitchService killSwitch;

    public KillSwitchGate(final FeatureKillSwitchService killSwitch) {
        this.killSwitch = killSwitch;
    }

    /** 自动路径（语义路由/自动降档/自动压缩等）是否放行。 */
    public boolean automatedPathAllowed() {
        return killSwitch.isAutomaticAllowed();
    }

    /** 当前状态（供审计/trace）。 */
    public FeatureKillSwitchService.FeatureState state() {
        return killSwitch.getState();
    }

    /**
     * 纯判定：给定状态，自动路径是否放行（可单测锁定三档语义）.
     *
     * @param state 功能状态
     * @return true 放行（仅 LIVE）
     */
    public static boolean allowsAutomated(final FeatureKillSwitchService.FeatureState state) {
        return state == FeatureKillSwitchService.FeatureState.LIVE;
    }
}
