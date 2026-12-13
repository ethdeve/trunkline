package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;
import reactor.core.publisher.Mono;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T1.3 G7 循环 bug 检测器单测：阈值关闭/Redis 缺失跳过、越窗记 LOOP_SUSPECTED、
 * 固定窗 TTL、失败 fail-open。
 *
 * @author Trunkline Team
 */
class LoopBugDetectorTest {

    private SavingsProperties properties;
    private SavingsConfigService configService;
    private ReactiveStringRedisTemplate redis;
    private ReactiveValueOperations<String, String> ops;
    private SecurityAuditService audit;
    private LoopBugDetector detector;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new SavingsProperties();
        properties.setLoopThreshold(20);
        properties.setDedupTtlSeconds(60);
        // 真 SavingsConfigService + 空覆盖：getInt 走 defaultInt → properties 字段
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        configService = new SavingsConfigService(properties, new SavingsRuntimeOverride(),
                noRedis, 1, false);

        redis = mock(ReactiveStringRedisTemplate.class);
        ops = mock(ReactiveValueOperations.class);
        lenient().when(redis.opsForValue()).thenReturn(ops);
        lenient().when(redis.expire(anyString(), any(Duration.class))).thenReturn(Mono.just(true));
        lenient().when(ops.increment(anyString())).thenReturn(Mono.just(1L));

        audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(Mono.empty());

        detector = new LoopBugDetector(provider(redis), configService, provider(audit));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T value) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    @Test
    @DisplayName("首计数设置固定窗 TTL，未越阈值不记审计")
    void firstCountSetsWindowTtlBelowThresholdNoAudit() {
        when(ops.increment(anyString())).thenReturn(Mono.just(1L));

        detector.record("tenant1", "summarize", "hash1");

        verify(ops).increment("savings:loop:tenant1:summarize:hash1");
        verify(redis).expire(anyString(), any(Duration.class));
        verify(audit, never()).recordEvent(any(SecurityAuditEvent.class));
    }

    @Test
    @DisplayName("恰越过阈值（threshold+1）的第一次记 LOOP_SUSPECTED 审计")
    void crossingThresholdFiresAuditOnce() {
        when(ops.increment(anyString())).thenReturn(Mono.just(21L));

        detector.record("tenant1", "summarize", "hash1");

        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertEquals(LoopBugDetector.ACTION_LOOP_SUSPECTED, captor.getValue().getAction());
        assertEquals("loop-detection", captor.getValue().getResource());
    }

    @Test
    @DisplayName("窗口内重复计数不再刷屏（只有 threshold+1 那次审计）")
    void repeatedCountsBeyondThresholdDoNotSpam() {
        when(ops.increment(anyString())).thenReturn(Mono.just(22L));

        detector.record("tenant1", "summarize", "hash1");

        verify(audit, never()).recordEvent(any(SecurityAuditEvent.class));
    }

    @Test
    @DisplayName("阈值<=0 时检测关闭，不碰 Redis")
    void zeroThresholdDisablesDetection() {
        properties.setLoopThreshold(0);

        detector.record("tenant1", "summarize", "hash1");

        verifyNoInteractions(redis);
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("Redis 未装配时 fail-open 跳过，不抛异常")
    void missingRedisSkipsGracefully() {
        final LoopBugDetector noRedis = new LoopBugDetector(provider(null), configService, provider(audit));

        assertDoesNotThrow(() -> noRedis.record("tenant1", "summarize", "hash1"));
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("Redis 计数失败 fail-open，不抛异常")
    void redisFailureFailsOpen() {
        when(ops.increment(anyString())).thenReturn(Mono.error(new IllegalStateException("redis down")));

        assertDoesNotThrow(() -> detector.record("tenant1", "summarize", "hash1"));
        verify(audit, never()).recordEvent(any(SecurityAuditEvent.class));
    }

    @Test
    @DisplayName("键段清洗：null taskType 归 unknown，冒号替换防键污染")
    void keySegmentsAreSanitized() {
        detector.record("tenant1", null, "hash1");

        verify(ops).increment("savings:loop:tenant1:unknown:hash1");
    }
}
