package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T2.1 G4: AnomalyDetector 纯判定 + 配置读取测试.
 */
@DisplayName("T2.1 异常流量检测器测试")
class AnomalyDetectorTest {

    private SavingsConfigService configService;
    private AnomalyDetector detector;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final SavingsProperties properties = new SavingsProperties();
        properties.setLoopThreshold(3);
        properties.setDedupTtlSeconds(60);
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        configService = new SavingsConfigService(properties, new SavingsRuntimeOverride(),
                noRedis, 1, false);
        detector = new AnomalyDetector(null, configService);
    }

    @Test
    @DisplayName("频率超阈值 → anomaly=true")
    void overThresholdIsAnomaly() {
        final AnomalySignal signal = AnomalyDetector.evaluate(
                AnomalySignal.Dimension.TOKEN, AnomalySignal.Pattern.FREQUENCY,
                60, 501, 500, false);
        assertTrue(signal.anomaly());
        assertEquals(501, signal.observed());
        assertEquals(500, signal.threshold());
    }

    @Test
    @DisplayName("等于阈值不算异常（严格 >）")
    void equalThresholdNotAnomaly() {
        assertFalse(AnomalyDetector.evaluate(
                AnomalySignal.Dimension.TOKEN, AnomalySignal.Pattern.FREQUENCY,
                60, 500, 500, false).anomaly());
    }

    @Test
    @DisplayName("白名单内直放：超阈值也不算异常")
    void whitelistedBypasses() {
        assertFalse(AnomalyDetector.evaluate(
                AnomalySignal.Dimension.COST, AnomalySignal.Pattern.OWNERSHIP,
                60, 9999, 500, true).anomaly());
    }

    @Test
    @DisplayName("阈值<=0 视为关闭")
    void nonPositiveThresholdDisables() {
        assertFalse(AnomalyDetector.evaluate(
                AnomalySignal.Dimension.TOKEN, AnomalySignal.Pattern.PATTERN,
                60, 100000, 0, false).anomaly());
    }

    @Test
    @DisplayName("tokenThreshold 复用 loop-threshold×100（默认 300）")
    void tokenThresholdFromLoopBaseline() {
        assertEquals(300L, detector.tokenThreshold());
        assertEquals(60L, detector.windowSeconds());
    }

    @Test
    @DisplayName("Redis 缺失时 accumulate fail-open 不抛")
    void accumulateFailOpenWithoutRedis() {
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                detector.accumulate("t1", AnomalySignal.Dimension.TOKEN,
                        AnomalySignal.Pattern.FREQUENCY, "owner", 100));
    }
}
