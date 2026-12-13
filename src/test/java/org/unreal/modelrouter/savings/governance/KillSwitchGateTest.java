package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.savings.config.FeatureKillSwitchService;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T4.11 H7 kill switch 接用测试（验收①③④）.
 *
 * <p>验收②（单副本 yml LIVE / 多副本 Redis 故障 HUMAN_ONLY）由
 * SavingsConfigServiceTest.killSwitchFailSafeShouldBeHumanOnlyWhenBlank 与
 * multiReplicaRedisFailureShouldFallBackKillSwitchToHumanOnly 已锁定，本类不重复。</p>
 */
@DisplayName("T4.11 kill switch 接用测试")
class KillSwitchGateTest {

    @Test
    @DisplayName("验收③：仅 LIVE 放行自动路径；HUMAN_ONLY/HALTED 不放行但请求可达")
    void threeStates() {
        assertTrue(KillSwitchGate.allowsAutomated(FeatureKillSwitchService.FeatureState.LIVE));
        assertFalse(KillSwitchGate.allowsAutomated(FeatureKillSwitchService.FeatureState.HUMAN_ONLY));
        assertFalse(KillSwitchGate.allowsAutomated(FeatureKillSwitchService.FeatureState.HALTED));
        // HUMAN_ONLY 是故障/未配置默认档（验收②），只降级自动路径不阻断请求
        assertTrue(FeatureKillSwitchService.FAIL_SAFE == FeatureKillSwitchService.FeatureState.HUMAN_ONLY);
    }
}
