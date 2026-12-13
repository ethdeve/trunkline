package org.unreal.modelrouter.savings.guard;

import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * S0 降级链价格守卫（OSS 默认实现）。
 *
 * <p>《节降成本·开发落地方案》T1.1 v1.4 订正：全仓 {@code CompletableFuture.anyOf}
 * 零命中，现状已是<b>串行按序重试</b>。本守卫只叠加两道闸——
 * ① 次数上限（{@code attemptNo <= max-fallback-attempts}）；
 * ② 全局重试预算闸（固定时间窗内全局放行次数上限，防重试风暴放大成本）。
 * <b>禁止</b>引入并行多发；不做价格单调比较（归 T4.2）。</p>
 *
 * <p>开关 {@code fallback.price-guard.enabled} 关闭时，所有判定直接放行，
 * 重试行为与改前逐跳一致（验收④）。开关读取走 {@link SavingsConfigService}——
 * A 类键多副本以 Redis 事实源为准，Redis 故障 fail-closed 回 true。</p>
 *
 * @author Trunkline Team
 */
@Component
@ConditionalOnMissingBean(FallbackPriceGuard.class)
public final class DefaultFallbackPriceGuard implements FallbackPriceGuard {

    /** 全局预算闸时间窗（毫秒）：1 秒内最多放行 GLOBAL_WINDOW_BUDGET 次重试放行。 */
    private static final long WINDOW_MS = 1000L;
    /** 全局预算闸单窗上限（固定常量，非配置键——45 键清单不新增）。 */
    private static final int GLOBAL_WINDOW_BUDGET = 1000;

    private final SavingsConfigService configService;
    private final AtomicLong windowStart = new AtomicLong(System.currentTimeMillis());
    private final AtomicInteger windowCount = new AtomicInteger(0);

    public DefaultFallbackPriceGuard(final SavingsConfigService configService) {
        this.configService = configService;
    }

    @Override
    public GuardVerdict check(final String serviceType, final int attemptNo) {
        // 开关关闭：逐跳放行，行为与改前一致（验收④）
        if (!configService.getBool(SavingsConfigKeys.FALLBACK_PRICE_GUARD_ENABLED.fullKey())) {
            return GuardVerdict.allow();
        }
        // 闸一：次数上限（验收①）
        final int maxAttempts = configService.getInt(SavingsConfigKeys.FALLBACK_MAX_ATTEMPTS.fullKey());
        if (attemptNo > maxAttempts) {
            return GuardVerdict.deny("ATTEMPT_LIMIT: attemptNo=" + attemptNo + " > max=" + maxAttempts);
        }
        // 闸二：全局重试预算（固定窗口，防重试风暴）。超额只拦本次，不污染窗口计数。
        if (!tryAcquireGlobalBudget()) {
            return GuardVerdict.deny("GLOBAL_BUDGET: window=" + WINDOW_MS + "ms, limit=" + GLOBAL_WINDOW_BUDGET);
        }
        return GuardVerdict.allow();
    }

    /** 固定窗口计数：超限回退，不污染窗口（超出部分不计入下一窗）。 */
    private boolean tryAcquireGlobalBudget() {
        final long now = System.currentTimeMillis();
        final long start = windowStart.get();
        if (now - start >= WINDOW_MS && windowStart.compareAndSet(start, now)) {
            windowCount.set(0); // 仅翻转窗口的线程重置，避免并发重复清零
        }
        final int count = windowCount.incrementAndGet();
        if (count > GLOBAL_WINDOW_BUDGET) {
            windowCount.decrementAndGet(); // 回退：被拒的不占预算
            return false;
        }
        return true;
    }
}
