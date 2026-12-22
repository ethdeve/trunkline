/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.ratelimit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * AI 助手限流（方案 §3.2 / §6.2）——每管理员每分钟 N 次，多副本 Redis 计数。
 *
 * <p>复用 {@code RedisSlidingWindowRateLimiter} 的 Lua 原子范式（ZSET 滑动窗口），
 * 但维度是 actor 而非 ServiceType/模型——RateLimitManager 绑定模型维度不适用。
 * 无 Redis 部署退本地计数（单副本够用），与既有退化口径一致。fail-open on Redis error。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantRateLimiter {

    private static final long WINDOW_MS = 60_000L;
    private static final String REDIS_PREFIX = "assistant:ratelimit:";

    private static final String LUA = String.join("\n",
            "local now = tonumber(ARGV[1])",
            "local window = tonumber(ARGV[2])",
            "local limit = tonumber(ARGV[3])",
            "redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, now - window)",
            "local count = redis.call('ZCARD', KEYS[1])",
            "if count < limit then",
            "  redis.call('ZADD', KEYS[1], now, ARGV[4])",
            "  redis.call('PEXPIRE', KEYS[1], ARGV[5])",
            "  return 1",
            "end",
            "return 0");
    private static final RedisScript<Long> SCRIPT = new DefaultRedisScript<>(LUA, Long.class);

    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final AssistantConfigService config;
    private final Map<String, LocalWindow> local = new ConcurrentHashMap<>();

    public AssistantRateLimiter(final ObjectProvider<StringRedisTemplate> redisProvider,
                                final AssistantConfigService config) {
        this.redisProvider = redisProvider;
        this.config = config;
    }

    /** 尝试获取一次配额：true=放行，false=超限（429）。 */
    public boolean tryAcquire(final String actorId) {
        final String actor = actorId == null ? "anonymous" : actorId;
        final int limit = config.getInt(AssistantConfigKeys.RATE_LIMIT_PER_MIN);
        final StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            return tryAcquireLocal(actor, limit);
        }
        try {
            final long now = System.currentTimeMillis();
            final String member = now + "-" + ThreadLocalRandom.current().nextLong(Long.MAX_VALUE);
            // execute 的第三参是 varargs：必须逐个展开。曾经把 List.of(...) 整体当作单个 ARGV
            // 传入，Lettuce 序列化时 ListN→String 强转 CCE，导致 Redis 限流每次都 fail-open
            // 放行（2026-12-22 实测发现），形同虚设。
            final Long allowed = redis.execute(SCRIPT,
                    List.of(REDIS_PREFIX + actor),
                    String.valueOf(now), String.valueOf(WINDOW_MS), String.valueOf(limit),
                    member, String.valueOf(WINDOW_MS * 2));
            return allowed == null || allowed == 1L;
        } catch (final RuntimeException e) {
            log.warn("AI 限流 Redis 失败，fail-open 放行: {}", e.toString());
            return true;
        }
    }

    /** 返回当前配置的每分钟上限（供 429 提示倒计时文案用）。 */
    public int limit() {
        return config.getInt(AssistantConfigKeys.RATE_LIMIT_PER_MIN);
    }

    private boolean tryAcquireLocal(final String actor, final int limit) {
        final long now = System.currentTimeMillis();
        final LocalWindow w = local.computeIfAbsent(actor, k -> new LocalWindow());
        synchronized (w) {
            w.stamps.removeIf(t -> now - t > WINDOW_MS);
            if (w.stamps.size() < limit) {
                w.stamps.add(now);
                return true;
            }
            return false;
        }
    }

    private static final class LocalWindow {
        private final java.util.ArrayDeque<Long> stamps = new java.util.ArrayDeque<>();
    }
}
