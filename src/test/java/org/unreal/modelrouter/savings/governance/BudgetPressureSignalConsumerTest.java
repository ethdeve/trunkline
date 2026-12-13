package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.auth.security.quota.QuotaAlertSignal;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * T4.5 G2 软预算降档联动测试（验收①②③④）.
 */
@DisplayName("T4.5 软预算降档测试")
class BudgetPressureSignalConsumerTest {

    private static QuotaAlertSignal signal(final String metric, final double usedPercent,
                                           final boolean critical, final String targetId) {
        return new QuotaAlertSignal("apiKey", targetId, "t1", "DAY", metric,
                (long) usedPercent, 100L, usedPercent, 0.8, critical);
    }

    @Test
    @DisplayName("验收①：usedPercent=80 产生告警但不降档；95/critical 才降档")
    void threshold95() {
        assertEquals(BudgetPressureSignalConsumer.Decision.NONE,
                BudgetPressureSignalConsumer.decide(signal("TOKENS", 80, false, "k1"), 95, List.of()));
        assertEquals(BudgetPressureSignalConsumer.Decision.SHIFT_DOWN,
                BudgetPressureSignalConsumer.decide(signal("TOKENS", 95, false, "k1"), 95, List.of()));
        assertEquals(BudgetPressureSignalConsumer.Decision.SHIFT_DOWN,
                BudgetPressureSignalConsumer.decide(signal("TOKENS", 80, true, "k1"), 95, List.of()),
                "critical=true 应降档");
    }

    @Test
    @DisplayName("验收②：核心业务白名单永不降档")
    void coreWhitelistNeverDownshifts() {
        assertEquals(BudgetPressureSignalConsumer.Decision.NONE,
                BudgetPressureSignalConsumer.decide(signal("TOKENS", 99, true, "core-k1"),
                        95, List.of("core-k1")));
    }

    @Test
    @DisplayName("验收④：metric=REQUESTS 不触发 token 降档")
    void requestsMetricIgnored() {
        assertEquals(BudgetPressureSignalConsumer.Decision.NONE,
                BudgetPressureSignalConsumer.decide(signal("REQUESTS", 99, true, "k1"), 95, List.of()));
        assertEquals(BudgetPressureSignalConsumer.Decision.NONE,
                BudgetPressureSignalConsumer.decide(null, 95, List.of()));
    }

    @Test
    @DisplayName("threshold<=0 时回落 95（告警侧阈值与本侧阈值解耦）")
    void fallbackThreshold() {
        assertEquals(BudgetPressureSignalConsumer.Decision.SHIFT_DOWN,
                BudgetPressureSignalConsumer.decide(signal("TOKENS", 96, false, "k1"), 0, List.of()));
        assertEquals(BudgetPressureSignalConsumer.Decision.NONE,
                BudgetPressureSignalConsumer.decide(signal("TOKENS", 80, false, "k1"), 0, List.of()));
    }
}
