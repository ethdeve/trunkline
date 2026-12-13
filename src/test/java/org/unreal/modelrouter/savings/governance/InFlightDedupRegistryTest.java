package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T1.3 G7 在途去重注册表单测。
 *
 * <p>验收①：10 并发同请求只产生 1 次下游执行（本地合并等待）。</p>
 *
 * @author Trunkline Team
 */
class InFlightDedupRegistryTest {

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T value) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private static ReactiveStringRedisTemplate redisReturning(final boolean acquired) {
        final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        final ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        lenient().when(redis.opsForValue()).thenReturn(ops);
        lenient().when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenReturn(Mono.just(acquired));
        lenient().when(redis.delete(anyString())).thenReturn(Mono.empty());
        return redis;
    }

    @Test
    @DisplayName("验收①：10 并发同请求只产生 1 次下游执行，结果共享")
    void concurrentSameKeyExecutesDownstreamOnce() {
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(null), provider(null));
        final AtomicInteger upstream = new AtomicInteger();

        final List<String> results = Flux.range(1, 10)
                .flatMap(i -> registry.wrap("t1|h1", 30,
                        Mono.defer(() -> Mono.just("resp-" + upstream.incrementAndGet())
                                .delayElement(Duration.ofMillis(100)))))
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(1, upstream.get(), "10 并发同键应只执行 1 次下游");
        assertEquals(10, results.size(), "等待者应全部拿到共享结果");
        assertTrue(results.stream().allMatch(r -> "resp-1".equals(r)), "结果应全部一致");
    }

    @Test
    @DisplayName("不同去重键各自独立执行")
    void distinctKeysExecuteIndependently() {
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(null), provider(null));
        final AtomicInteger upstream = new AtomicInteger();

        Flux.merge(
                registry.wrap("t1|hashA", 30, Mono.defer(() ->
                        Mono.just(upstream.incrementAndGet()).delayElement(Duration.ofMillis(50)))),
                registry.wrap("t1|hashB", 30, Mono.defer(() ->
                        Mono.just(upstream.incrementAndGet()).delayElement(Duration.ofMillis(50)))))
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(2, upstream.get(), "不同键不应互相合并");
    }

    @Test
    @DisplayName("首领终态后本地表移除，新请求重新执行")
    void completedLeaderAllowsNewExecution() {
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(null), provider(null));
        final AtomicInteger upstream = new AtomicInteger();

        registry.wrap("t1|h", 30, Mono.fromCallable(upstream::incrementAndGet))
                .block(Duration.ofSeconds(2));
        registry.wrap("t1|h", 30, Mono.fromCallable(upstream::incrementAndGet))
                .block(Duration.ofSeconds(2));

        assertEquals(2, upstream.get(), "首个请求完成后，新请求应重新发起下游执行");
        assertEquals(0, registry.inFlightCount(), "终态后在途表应为空");
    }

    @Test
    @DisplayName("下游失败同样被等待者共享（防失败风暴）")
    void downstreamErrorIsSharedToWaiters() {
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(null), provider(null));
        final AtomicInteger upstream = new AtomicInteger();

        final Mono<Object> first = registry.wrap("t1|err", 30, Mono.defer(() ->
                Mono.delay(Duration.ofMillis(50))
                        .then(Mono.<Object>error(new IllegalStateException("boom-"
                                + upstream.incrementAndGet())))));
        final Mono<Object> waiter = registry.wrap("t1|err", 30, Mono.defer(() ->
                Mono.just((Object) "should-not-run")));

        final List<Object> outcomes = Flux.merge(
                        first.onErrorResume(e -> Mono.just(e)),
                        waiter.onErrorResume(e -> Mono.just(e)))
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(1, upstream.get(), "首领失败后等待者不应再发下游");
        assertEquals(2, outcomes.size(), "首领与等待者都收到失败结果");
        assertTrue(outcomes.stream().allMatch(o -> o instanceof IllegalStateException),
                "失败应被共享给等待者");
    }

    @Test
    @DisplayName("跨副本重复：Redis SETNX 返回 false → 记 INFLIGHT_DUPLICATE 审计，仍执行")
    void crossReplicaDuplicateIsAuditedButStillExecutes() {
        final ReactiveStringRedisTemplate redis = redisReturning(false);
        final SecurityAuditService audit = mock(SecurityAuditService.class);
        when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(Mono.empty());
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(redis), provider(audit));

        final String result = registry.wrap("t1|dup", 30, Mono.just("ok"))
                .block(Duration.ofSeconds(2));

        assertEquals("ok", result, "跨副本重复时本副本仍按首领执行（fail-open）");
        final ArgumentCaptor<SecurityAuditEvent> captor =
                ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        assertEquals(InFlightDedupRegistry.ACTION_INFLIGHT_DUPLICATE,
                captor.getValue().getAction());
    }

    @Test
    @DisplayName("首领路径写跨副本标记，终态后清理")
    void redisMarkerSetOnLeaderAndClearedOnTerminal() {
        final ReactiveStringRedisTemplate redis = redisReturning(true);
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(redis), provider(null));

        registry.wrap("t1|mk", 30, Mono.just("ok")).block(Duration.ofSeconds(2));

        verify(redis).opsForValue();
        verify(redis).delete(InFlightDedupRegistry.REDIS_KEY_PREFIX + "t1|mk");
    }

    @Test
    @DisplayName("TTL<=0 时跳过 Redis 标记（仅本地合并）")
    void nonPositiveTtlSkipsRedis() {
        final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        final InFlightDedupRegistry registry =
                new InFlightDedupRegistry(provider(redis), provider(null));

        final String result = registry.wrap("t1|no", 0, Mono.just("ok")).block(Duration.ofSeconds(2));

        assertEquals("ok", result);
        verifyNoInteractions(redis);
    }
}
