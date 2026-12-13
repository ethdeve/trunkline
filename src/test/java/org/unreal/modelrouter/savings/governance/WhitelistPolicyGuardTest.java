package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2.4 G5 白名单策略状态机 + 守卫测试（验收①②③④）.
 */
@DisplayName("T2.4 白名单策略测试")
class WhitelistPolicyGuardTest {

    @Test
    @DisplayName("验收①：dry-run / rollback 只记不拦截")
    void dryRunAndRollbackNeverBlock() {
        assertFalse(WhitelistPolicyGuard.shouldBlock(PolicyStateMachine.State.DRY_RUN, 100, "any", true));
        assertFalse(WhitelistPolicyGuard.shouldBlock(PolicyStateMachine.State.ROLLBACK, 100, "any", true));
        // 未违规任何模式都不拦截
        assertFalse(WhitelistPolicyGuard.shouldBlock(PolicyStateMachine.State.ENFORCE, 100, "any", false));
    }

    @Test
    @DisplayName("验收②：canary 按比例拦截（同请求键判定稳定）")
    void canaryBlocksByPercent() {
        // canary 0 → 全放行；canary 100 → 全拦截
        assertFalse(WhitelistPolicyGuard.shouldBlock(PolicyStateMachine.State.CANARY, 0, "req-x", true));
        assertTrue(WhitelistPolicyGuard.shouldBlock(PolicyStateMachine.State.CANARY, 100, "req-x", true));
        // canary 50：同一 key 判定稳定（多副本一致）
        final boolean first = WhitelistPolicyGuard.shouldBlock(PolicyStateMachine.State.CANARY, 50, "req-y", true);
        for (int i = 0; i < 10; i++) {
            assertEquals(first, WhitelistPolicyGuard.shouldBlock(
                    PolicyStateMachine.State.CANARY, 50, "req-y", true), "同请求键判定必须稳定");
        }
        // bucket 落在 0~99
        for (int i = 0; i < 1000; i++) {
            final int b = WhitelistPolicyGuard.bucket("req-" + i);
            assertTrue(b >= 0 && b < 100);
        }
    }

    @Test
    @DisplayName("验收③：enforce 全量拦截")
    void enforceBlocksAll() {
        for (int i = 0; i < 100; i++) {
            assertTrue(WhitelistPolicyGuard.shouldBlock(
                    PolicyStateMachine.State.ENFORCE, 0, "req-" + i, true));
        }
    }

    @Test
    @DisplayName("验收④：rollback 回到上一版本号并转 DRY_RUN")
    void rollbackToPreviousVersion() {
        final PolicyStateMachine machine = new PolicyStateMachine();
        PolicyStateMachine.Snapshot snap = PolicyStateMachine.initial();
        assertEquals(1, snap.version());
        assertEquals(PolicyStateMachine.State.DRY_RUN, snap.state());

        snap = machine.next(snap, 50, false);
        assertEquals(PolicyStateMachine.State.CANARY, snap.state());
        assertEquals(2, snap.version());
        snap = machine.next(snap, 100, false);
        assertEquals(PolicyStateMachine.State.ENFORCE, snap.state());
        assertEquals(3, snap.version());

        snap = machine.next(snap, 0, true);
        assertEquals(PolicyStateMachine.State.ROLLBACK, snap.state());
        assertEquals(2, snap.version(), "rollback 回退到上一版本号");
    }

    @Test
    @DisplayName("状态机：未知字符串回落 DRY_RUN 安全态；ENFORCE 终态幂等")
    void parseAndIdempotence() {
        assertEquals(PolicyStateMachine.State.DRY_RUN, PolicyStateMachine.parse("nonsense"));
        assertEquals(PolicyStateMachine.State.DRY_RUN, PolicyStateMachine.parse(null));
        assertEquals(PolicyStateMachine.State.ENFORCE, PolicyStateMachine.parse("enforce"));

        final PolicyStateMachine machine = new PolicyStateMachine();
        final PolicyStateMachine.Snapshot enforced =
                new PolicyStateMachine.Snapshot(PolicyStateMachine.State.ENFORCE, 5, 0);
        final PolicyStateMachine.Snapshot again = machine.next(enforced, 50, false);
        assertEquals(PolicyStateMachine.State.ENFORCE, again.state());
        assertEquals(6, again.version());
    }

    @Test
    @DisplayName("ApiKey 端点白名单判定：model + endpoint 两维正交")
    void apiKeyEndpointViolation() {
        final ApiKey key = ApiKey.builder()
                .allowedGroups(List.of("gpt-4o"))
                .allowedEndpoints(List.of("/v1/chat/completions"))
                .build();
        assertFalse(WhitelistPolicyGuard.violates(key, "gpt-4o", "/v1/chat/completions"));
        assertTrue(WhitelistPolicyGuard.violates(key, "gpt-4o", "/v1/embeddings"), "端点不在名单 → 违规");
        assertTrue(WhitelistPolicyGuard.violates(key, "claude-3", "/v1/chat/completions"), "模型不在名单 → 违规");

        final ApiKey legacy = ApiKey.builder().build();
        assertFalse(WhitelistPolicyGuard.violates(legacy, "any", "/any"), "空白名单兼容老 Key 全放行");
        assertFalse(WhitelistPolicyGuard.violates(null, "any", "/any"));
    }
}
