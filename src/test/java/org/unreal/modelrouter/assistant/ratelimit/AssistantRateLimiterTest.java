/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redis 限流参数回归：execute 第三参是 varargs，曾把 List.of(...) 整体当单个 ARGV 传入，
 * Lettuce 序列化 ListN→String 强转 CCE，fail-open 放行导致限流形同虚设（2026-12-22 实测）。
 */
class AssistantRateLimiterTest {

    @Test
    @DisplayName("Redis 路径：ARGS 逐个展开为字符串，不得再传 List 容器")
    void luaArgsAreFlatStrings() {
        @SuppressWarnings("unchecked")
        final ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        final StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.execute(any(), anyList(),
                any(), any(), any(), any(), any())).thenReturn(1L);

        final AssistantConfigService config = mock(AssistantConfigService.class);
        when(config.getInt(AssistantConfigKeys.RATE_LIMIT_PER_MIN)).thenReturn(20);
        final AssistantRateLimiter limiter = new AssistantRateLimiter(provider, config);

        assertTrue(limiter.tryAcquire("alice"), "Redis 放行须直接生效");

        // ARGV 应为 5 个纯字符串（now/window/limit/member/ttl），任何一个是 List 即回归复发
        final ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(redis).execute(any(), anyList(), args.capture(), args.capture(),
                args.capture(), args.capture(), args.capture());
        final List<Object> values = args.getAllValues();
        assertEquals(5, values.size());
        for (final Object v : values) {
            assertTrue(v instanceof String, "ARGV 必须是 String，实际: " + v.getClass());
        }
    }

    @Test
    @DisplayName("无 Redis 退本地窗口：限额内放行、超限拒绝")
    void localWindowEnforcesLimit() {
        @SuppressWarnings("unchecked")
        final ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        final AssistantConfigService config = mock(AssistantConfigService.class);
        when(config.getInt(AssistantConfigKeys.RATE_LIMIT_PER_MIN)).thenReturn(2);
        final AssistantRateLimiter limiter = new AssistantRateLimiter(provider, config);

        assertTrue(limiter.tryAcquire("bob"));
        assertTrue(limiter.tryAcquire("bob"));
        assertTrue(!limiter.tryAcquire("bob"), "第 3 次应超限拒绝");
        assertTrue(limiter.tryAcquire("carol"), "不同 actor 独立计数");
    }
}
