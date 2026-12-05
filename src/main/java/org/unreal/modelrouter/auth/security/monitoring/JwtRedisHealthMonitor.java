package org.unreal.modelrouter.auth.security.monitoring;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.cache.JwtBlacklistCacheManager;
import org.unreal.modelrouter.auth.security.config.RedisJwtCacheConfiguration;
import org.unreal.modelrouter.common.health.HealthDetails;
import org.unreal.modelrouter.config.health.JwtRedisHealthProperties;

import java.time.Duration;
import java.util.Map;

/**
 * JWT Redis健康监控器
 * 监控JWT相关的Redis服务健康状态
 *
 * <p><b>装配条件（F1，多副本启动修复）</b>：本类强依赖 {@link JwtBlacklistCacheManager}
 * （装配条件 {@code trunkline.security.jwt.blacklist.redis.enabled=true}）与
 * {@code RedisJwtHealthChecker}（装配条件 {@code trunkline.security.jwt.persistence.redis.enabled=true}）。
 * 仅开 persistence 而漏开 blacklist 时，{@code JwtBlacklistCacheManager} bean 缺失 → 启动即挂；
 * 因此本监控器要求<b>两个开关同时为 true</b>，与依赖 bean 同进退。
 * 探测层 fail-open：不开监控不影响主流程，只是少了 JWT Redis 健康端点。
 *
 * <p><b>P10 fail-health 开关</b>：Redis 不可用时默认仍判 DOWN（保持既有行为）；
 * {@code trunkline.security.jwt.redis-health.fail-health=false} 时降级为 UP + 影响面详情，
 * 避免编排层因依赖抖动摘流/重启仍在正常服务的副本。开关由
 * {@link JwtRedisHealthProperties} 绑定，每次检查实时读取。</p>
 */
@Slf4j
@Component("jwtRedisHealthIndicator")
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = {
                "trunkline.security.jwt.persistence.redis.enabled",
                "trunkline.security.jwt.blacklist.redis.enabled"
        },
        havingValue = "true")
public class JwtRedisHealthMonitor implements HealthIndicator {

    private final ReactiveRedisTemplate<String, String> redisTemplate;
    private final JwtBlacklistCacheManager cacheManager;
    private final RedisJwtCacheConfiguration.RedisJwtHealthChecker healthChecker;
    /** P10：Redis 故障是否拖垮整体健康；@Autowired(required=false) 风格由 @RequiredArgsConstructor 注入，生产恒注册。 */
    private final JwtRedisHealthProperties healthProperties;
    
    private static final String HEALTH_CHECK_KEY = "jwt:health_monitor";
    private static final Duration HEALTH_CHECK_TIMEOUT = Duration.ofSeconds(5);
    
    @Override
    public Health health() {
        try {
            Health.Builder builder = Health.up();
            
            // 检查Redis连接
            boolean redisHealthy = checkRedisConnection();
            if (!redisHealthy) {
                return unavailable("Redis connection is not available");
            }
            
            builder.withDetail("redis", "Connected");
            
            // 检查JWT持久化功能
            boolean persistenceHealthy = checkJwtPersistence();
            builder.withDetail("jwt-persistence", persistenceHealthy ? "Healthy" : "Issues detected");
            
            // 检查黑名单缓存功能
            Map<String, Object> cacheStats = checkBlacklistCache();
            builder.withDetail("blacklist-cache", cacheStats);
            
            // 检查Redis性能
            Map<String, Object> performanceStats = checkRedisPerformance();
            builder.withDetail("performance", performanceStats);
            
            // 综合健康状态
            if (persistenceHealthy && !cacheStats.containsKey("error")) {
                return builder.build();
            } else {
                // DEGRADED 不是 UP，同样会让整体 health 变成 503；
                // fail-health=false 时降级为 UP + 警告详情。
                Health.Builder degraded = healthProperties.isFailHealth() ? builder.status("DEGRADED") : builder;
                return degraded
                    .withDetail("warning", "Some JWT Redis features have issues")
                    .withDetail("fail-health", healthProperties.isFailHealth())
                    .build();
            }

        } catch (Exception e) {
            log.error("JWT Redis health check failed: {}", HealthDetails.safeMessage(e), e);
            Health.Builder builder = healthProperties.isFailHealth() ? Health.down() : Health.up();
            return builder
                .withDetail("error", HealthDetails.safeMessage(e))
                .withDetail("status", "Health check failed")
                .withDetail("fail-health", healthProperties.isFailHealth())
                .build();
        }
    }

    /**
     * Redis 不可用时的健康结果：fail-health=true 报 DOWN，否则报 UP 并在 details 里说明影响面。
     */
    private Health unavailable(final String reason) {
        Health.Builder builder = healthProperties.isFailHealth() ? Health.down() : Health.up();
        return builder
            .withDetail("redis", "Connection failed")
            .withDetail("status", reason)
            .withDetail("fail-health", healthProperties.isFailHealth())
            .withDetail("impact", healthProperties.isFailHealth()
                ? "整体健康端点判定为 DOWN，按该端点的编排探针会摘流或重启副本"
                : "限流与配额 fail-open、JWT 黑名单可能失效；本副本仍可接收流量")
            .build();
    }
    
    /**
     * 检查Redis连接状态
     */
    private boolean checkRedisConnection() {
        try {
            return healthChecker.isHealthy();
        } catch (Exception e) {
            log.warn("Redis connection check failed: {}", e.getMessage());
            return false;
        }
    }
    
    /**
     * 检查JWT持久化功能
     */
    private boolean checkJwtPersistence() {
        try {
            String testKey = HEALTH_CHECK_KEY + ":persistence";
            String testValue = "test_" + System.currentTimeMillis();
            
            // 测试写入
            Boolean setResult = redisTemplate.opsForValue()
                .set(testKey, testValue, Duration.ofSeconds(10))
                .block(HEALTH_CHECK_TIMEOUT);
            
            if (!Boolean.TRUE.equals(setResult)) {
                return false;
            }
            
            // 测试读取
            String getValue = redisTemplate.opsForValue()
                .get(testKey)
                .block(HEALTH_CHECK_TIMEOUT);
            
            if (!testValue.equals(getValue)) {
                return false;
            }
            
            // 测试删除
            Long deleteResult = redisTemplate.delete(testKey)
                .block(HEALTH_CHECK_TIMEOUT);
            
            return deleteResult != null && deleteResult > 0;
            
        } catch (Exception e) {
            log.warn("JWT persistence health check failed: {}", e.getMessage());
            return false;
        }
    }
    
    /**
     * 检查黑名单缓存功能
     */
    private Map<String, Object> checkBlacklistCache() {
        try {
            Map<String, Object> stats = cacheManager.getBlacklistCacheStats()
                .block(HEALTH_CHECK_TIMEOUT);
            
            if (stats == null) {
                return Map.of("error", "Failed to get cache stats");
            }
            
            // 添加健康状态指标
            stats.put("healthy", true);
            stats.put("lastCheck", System.currentTimeMillis());
            
            return stats;
            
        } catch (Exception e) {
            log.warn("Blacklist cache health check failed: {}", e.getMessage());
            return Map.of(
                "error", HealthDetails.safeMessage(e),
                "healthy", false,
                "lastCheck", System.currentTimeMillis()
            );
        }
    }
    
    /**
     * 检查Redis性能指标
     */
    private Map<String, Object> checkRedisPerformance() {
        try {
            long startTime = System.currentTimeMillis();
            
            // 测试简单操作的响应时间
            String testKey = HEALTH_CHECK_KEY + ":performance";
            String testValue = "perf_test";
            
            redisTemplate.opsForValue()
                .set(testKey, testValue, Duration.ofSeconds(5))
                .block(HEALTH_CHECK_TIMEOUT);
            
            redisTemplate.opsForValue()
                .get(testKey)
                .block(HEALTH_CHECK_TIMEOUT);
            
            long responseTime = System.currentTimeMillis() - startTime;
            
            // 清理测试键
            redisTemplate.delete(testKey).subscribe();
            
            return Map.of(
                "responseTime", responseTime + "ms",
                "status", responseTime < 100 ? "excellent" 
                : responseTime < 500 ? "good"
                : responseTime < 1000 ? "acceptable" : "slow",
                "threshold", "< 100ms excellent, < 500ms good, < 1000ms acceptable",
                "lastCheck", System.currentTimeMillis()
            );
            
        } catch (Exception e) {
            log.warn("Redis performance check failed: {}", e.getMessage());
            return Map.of(
                "error", HealthDetails.safeMessage(e),
                "status", "failed",
                "lastCheck", System.currentTimeMillis()
            );
        }
    }
    
    /**
     * 获取详细的健康报告
     */
    public Map<String, Object> getDetailedHealthReport() {
        try {
            Map<String, Object> report = new java.util.HashMap<>();
            
            // Redis连接信息
            report.put("redis", Map.of(
                "connected", checkRedisConnection(),
                "connectionInfo", healthChecker.getConnectionInfo()
            ));
            
            // JWT持久化状态
            report.put("jwtPersistence", Map.of(
                "healthy", checkJwtPersistence(),
                "features", Map.of(
                    "tokenStorage", "enabled",
                    "blacklistCache", "enabled",
                    "ttlManagement", "enabled",
                    "autoCleanup", "enabled"
                )
            ));
            
            // 黑名单缓存详细信息
            Map<String, Object> cacheStats = checkBlacklistCache();
            report.put("blacklistCache", cacheStats);
            
            // 性能指标
            Map<String, Object> performanceStats = checkRedisPerformance();
            report.put("performance", performanceStats);
            
            // 系统信息
            report.put("system", Map.of(
                "timestamp", System.currentTimeMillis(),
                "timezone", java.time.ZoneId.systemDefault().toString(),
                "javaVersion", System.getProperty("java.version"),
                "springBootVersion", org.springframework.boot.SpringBootVersion.getVersion()
            ));
            
            return report;
            
        } catch (Exception e) {
            log.error("Failed to generate detailed health report: {}", e.getMessage(), e);
            return Map.of(
                "error", HealthDetails.safeMessage(e),
                "timestamp", System.currentTimeMillis()
            );
        }
    }
    
    /**
     * 获取Redis连接池状态
     */
    public Map<String, Object> getConnectionPoolStatus() {
        try {
            // 这里可以添加连接池状态检查
            // 由于Lettuce的连接池信息获取比较复杂，这里提供基本信息
            return Map.of(
                "type", "Lettuce",
                "status", "active",
                "lastCheck", System.currentTimeMillis(),
                "note", "Detailed pool metrics require additional configuration"
            );
            
        } catch (Exception e) {
            log.warn("Failed to get connection pool status: {}", e.getMessage());
            return Map.of(
                "error", HealthDetails.safeMessage(e),
                "lastCheck", System.currentTimeMillis()
            );
        }
    }
}