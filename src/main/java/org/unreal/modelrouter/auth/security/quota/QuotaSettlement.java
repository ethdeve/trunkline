package org.unreal.modelrouter.auth.security.quota;

import java.time.LocalDateTime;

/**
 * 配额结算（一次模型调用结束后的冲正）。
 *
 * <p>冲正规则：</p>
 * <ul>
 *   <li>成功：token 冲正量 = {@code actualTokens - estimatedTokens}（按实际用量修正预留值），
 *       请求数不变；</li>
 *   <li>失败（{@link #failed()} 为 {@code true}）：整笔回滚，token 冲正量为
 *       {@code -estimatedTokens}、请求数冲正量为 {@code -1}。</li>
 * </ul>
 *
 * <p><b>窗口口径（2026-12 评审修复）</b>：冲正按<b>预留时刻</b>所属窗口落账（
 * {@code reservedAt}）——预留把用量记进了预留时刻窗口的计数器，结算必须从同一个
 * 计数器里减掉，否则跨窗口边界（如 23:59:58 预留、00:00:02 结算）时按结算时刻
 * 重算出的新窗口槽位不存在，冲正被整体丢弃，旧窗口的预留量虚占到期满。
 * {@code reservedAt} 为 {@code null}（旧构造 / 直调回滚）时回落结算时刻，
 * 保持既有调用行为。</p>
 *
 * @param dimension       请求维度，{@code null} 时归一化为 {@link QuotaDimension#empty()}
 * @param estimatedTokens 预留时使用的预估 token 数（负数按 0 处理）
 * @param actualTokens    实际消耗 token 数（负数按 0 处理；失败时忽略）
 * @param failed          本次调用是否失败（失败时回滚整笔预留）
 * @param reservedAt      预留时刻（窗口键据此计算）；{@code null} 时回落结算时刻
 * @author JAiRouter Team
 */
public record QuotaSettlement(QuotaDimension dimension, long estimatedTokens, long actualTokens, boolean failed,
                              LocalDateTime reservedAt) {

    /**
     * 兼容构造（旧四参调用方 / 测试）：窗口键回落结算时刻。
     */
    public QuotaSettlement(final QuotaDimension dimension, final long estimatedTokens,
                           final long actualTokens, final boolean failed) {
        this(dimension, estimatedTokens, actualTokens, failed, null);
    }

    /**
     * 规范化构造：维度 {@code null} 折叠为空维度，token 数负数钳制为 0。
     */
    public QuotaSettlement {
        dimension = dimension == null ? QuotaDimension.empty() : dimension;
        estimatedTokens = Math.max(estimatedTokens, 0L);
        actualTokens = Math.max(actualTokens, 0L);
    }

    /**
     * token 冲正量。
     *
     * @return 失败时返回 {@code -estimatedTokens}，否则返回 {@code actualTokens - estimatedTokens}
     */
    public long tokenDelta() {
        return failed ? -estimatedTokens : actualTokens - estimatedTokens;
    }

    /**
     * 请求数冲正量。
     *
     * @return 失败时返回 {@code -1}，否则返回 {@code 0}
     */
    public long requestDelta() {
        return failed ? -1L : 0L;
    }
}
