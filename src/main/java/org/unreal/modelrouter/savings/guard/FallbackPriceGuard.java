package org.unreal.modelrouter.savings.guard;

/**
 * S0 降级链价格守卫（OSS 契约）。
 *
 * <p>《节降成本·开发落地方案》T1.1：<b>只</b>在重试决策点对"是否放行本次重试"
 * 做判定——次数上限 + 全局重试预算闸。<b>不做</b>价格单调比较（当前代码无
 * "降级链换模型"路径，同模型换实例不存在价格单调问题；换模型比价归 T4.2
 * {@code NetSavingGuard}）。</p>
 *
 * <p>企业版如需覆盖，只能覆盖次数上限策略，不得重复实现价格单调校验。</p>
 *
 * @author Trunkline Team
 */
public interface FallbackPriceGuard {

    /**
     * 判定是否允许第 {@code attemptNo} 次重试。
     *
     * @param serviceType 服务类型（chat / embedding / ...，仅作审计标注，默认实现不区分）
     * @param attemptNo   本次即将发生的重试序号（从 1 开始，= retryCount + 1）
     * @return 判定结果
     */
    GuardVerdict check(String serviceType, int attemptNo);

    /** 全局预算闸的默认上限（可被企业覆盖；对应 max-fallback-attempts 的 B 类键）。 */
    int DEFAULT_MAX_ATTEMPTS = 2;
}
