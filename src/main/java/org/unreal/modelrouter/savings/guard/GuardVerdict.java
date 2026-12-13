package org.unreal.modelrouter.savings.guard;

/**
 * 降级链价格守卫的判定结果。
 *
 * <p>《节降成本·开发落地方案》T1.1：守卫只回答"这一次重试要不要放行"，
 * 不做价格单调比较（换模型比价归 T4.2 {@code NetSavingGuard}）。</p>
 *
 * @param allowed 是否允许本次重试
 * @param reason  拒绝原因（放行时为空串），供审计 details 标注
 * @author Trunkline Team
 */
public record GuardVerdict(boolean allowed, String reason) {

    /** 放行。 */
    public static GuardVerdict allow() {
        return new GuardVerdict(true, "");
    }

    /** 拒绝，带原因。 */
    public static GuardVerdict deny(final String reason) {
        return new GuardVerdict(false, reason == null ? "" : reason);
    }
}
