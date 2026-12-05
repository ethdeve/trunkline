package org.unreal.modelrouter.auth.security.monitoring;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.unreal.modelrouter.auth.security.cache.JwtBlacklistCacheManager;
import org.unreal.modelrouter.auth.security.config.RedisJwtCacheConfiguration;
import org.unreal.modelrouter.config.health.JwtRedisHealthProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * P10：JWT Redis 健康探针的 fail-health 开关行为。
 *
 * <p>默认 true 保持既有行为（Redis 不可用 → DOWN）；显式关掉后只报 UP + 影响面详情，
 * 避免编排层因依赖抖动摘流/重启仍在正常服务的副本。</p>
 */
@DisplayName("JWT Redis 健康探针 fail-health 开关")
class JwtRedisHealthMonitorFailHealthTest {

    @SuppressWarnings("unchecked")
    private static JwtRedisHealthMonitor monitorWith(boolean failHealth) {
        ReactiveRedisTemplate<String, String> redisTemplate = mock(ReactiveRedisTemplate.class);
        JwtBlacklistCacheManager cacheManager = mock(JwtBlacklistCacheManager.class);
        RedisJwtCacheConfiguration.RedisJwtHealthChecker checker =
                mock(RedisJwtCacheConfiguration.RedisJwtHealthChecker.class);
        when(checker.isHealthy()).thenReturn(false);

        JwtRedisHealthProperties properties = new JwtRedisHealthProperties();
        properties.setFailHealth(failHealth);
        return new JwtRedisHealthMonitor(redisTemplate, cacheManager, checker, properties);
    }

    @Test
    @DisplayName("默认 fail-health=true：Redis 不可用判 DOWN，附 fail-health 与影响面")
    void redisDownWithFailHealthOn_isDown() {
        Health health = monitorWith(true).health();

        assertEquals(Status.DOWN.getCode(), health.getStatus().getCode());
        assertEquals(true, health.getDetails().get("fail-health"));
        assertEquals("Connection failed", health.getDetails().get("redis"));
    }

    @Test
    @DisplayName("fail-health=false：Redis 不可用仍报 UP，details 说明影响面")
    void redisDownWithFailHealthOff_isUpWithImpact() {
        Health health = monitorWith(false).health();

        assertEquals(Status.UP.getCode(), health.getStatus().getCode());
        assertEquals(false, health.getDetails().get("fail-health"));
        assertEquals("限流与配额 fail-open、JWT 黑名单可能失效；本副本仍可接收流量",
                health.getDetails().get("impact"));
    }
}
