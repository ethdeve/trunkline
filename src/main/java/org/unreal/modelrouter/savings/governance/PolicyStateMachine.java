/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * G5 白名单策略状态机（T2.4）——dry-run → canary → enforce → rollback.
 *
 * <p>策略以代码形式冻结在服务端，状态机只做<b>状态迁移与版本号管理</b>，不直接拦截请求
 * （拦截判定在 {@link WhitelistPolicyGuard}）。四态语义：</p>
 * <ul>
 *   <li>DRY_RUN：只记违规、不拦截；</li>
 *   <li>CANARY：按 canary 比例拦截，比例 0 等价 dry-run，1 等价 enforce；</li>
 *   <li>ENFORCE：全量拦截；</li>
 *   <li>ROLLBACK：回到上一版本号策略并转 DRY_RUN（安全态）。</li>
 * </ul>
 *
 * <p><b>不可变迁移</b>：{@link #next(State, int, boolean)} 返回新快照，不修改入参——
 * 状态读多写少、多副本各持本地副本，版本比较用 snapshot.version 防止旧版本回滚覆盖。</p>
 *
 * @author Trunkline Team
 */
@Component
public class PolicyStateMachine {

    /** 策略状态。 */
    public enum State {
        DRY_RUN, CANARY, ENFORCE, ROLLBACK
    }

    /** 策略快照：状态 + 单调递增版本号 + canary 比例（0~100）。 */
    public record Snapshot(State state, int version, int canaryPercent) {
        public Snapshot {
            Objects.requireNonNull(state);
        }
    }

    /** 初始快照：DRY_RUN / v1 / canary 0。 */
    public static Snapshot initial() {
        return new Snapshot(State.DRY_RUN, 1, 0);
    }

    /**
     * 推进状态机一步。
     *
     * @param current        当前快照
     * @param canaryPercent  canary 比例（进入 CANARY 时生效，0~100）
     * @param rollbackToPrev true 时从任意态回退到上一版本号（最小 1）并转 DRY_RUN
     * @return 新快照
     */
    public Snapshot next(final Snapshot current, final int canaryPercent,
                         final boolean rollbackToPrev) {
        if (current == null) {
            return initial();
        }
        if (rollbackToPrev) {
            final int prev = Math.max(1, current.version() - 1);
            return new Snapshot(State.ROLLBACK, prev, 0);
        }
        final int pct = Math.max(0, Math.min(100, canaryPercent));
        final State next = switch (current.state()) {
            case DRY_RUN -> State.CANARY;
            case CANARY -> State.ENFORCE;
            case ENFORCE -> State.ENFORCE;   // 终态，幂等
            case ROLLBACK -> State.DRY_RUN;  // 回滚后重新灰度
        };
        return new Snapshot(next, current.version() + 1, pct);
    }

    /** 从配置字符串解析状态（大小写不敏感；未知值回落 DRY_RUN 安全态）。 */
    public static State parse(final String mode) {
        if (mode == null || mode.isBlank()) {
            return State.DRY_RUN;
        }
        try {
            return State.valueOf(mode.trim().toUpperCase());
        } catch (final IllegalArgumentException e) {
            return State.DRY_RUN;
        }
    }
}
