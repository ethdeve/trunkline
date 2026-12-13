package org.unreal.modelrouter.router.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T4.9 S7 语义缓存测试（验收①②③④）.
 */
@DisplayName("T4.9 语义缓存测试")
class SemanticCacheTest {

    private SavingsProperties props;
    private SavingsConfigService config;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T v) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(v);
        return p;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        props = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        config = new SavingsConfigService(props, new SavingsRuntimeOverride(), noRedis, 1, false);
    }

    @Test
    @DisplayName("验收①：双阈值灰区仲裁（高置信命中/低置信不中/灰区待裁）")
    void dualThreshold() {
        assertEquals(SemanticCache.Verdict.HIT, SemanticCache.verdict(0.95, 0.93, 0.85));
        assertEquals(SemanticCache.Verdict.MISS, SemanticCache.verdict(0.80, 0.93, 0.85));
        assertEquals(SemanticCache.Verdict.GREY_ZONE, SemanticCache.verdict(0.90, 0.93, 0.85));
    }

    @Test
    @DisplayName("验收②：缓存键含租户+kbVersion，跨租户命中 0")
    void tenantPartition() {
        final String a = SemanticCache.cacheKey("t1", "v2", "hello");
        final String b = SemanticCache.cacheKey("t2", "v2", "hello");
        final String c = SemanticCache.cacheKey("t1", "v3", "hello");
        assertFalse(a.equals(b), "跨租户键必须不同");
        assertFalse(a.equals(c), "kbVersion 变更键必须不同");
        assertTrue(SemanticCache.cacheKey(null, null, "x").startsWith("semcache:default:v0:"));
    }

    @Test
    @DisplayName("验收④：不该缓存清单绕过（实时/个性化/私有/副作用/短指代）")
    void neverCacheBypass() {
        assertTrue(SemanticCache.shouldBypass("现在股价多少"));
        assertTrue(SemanticCache.shouldBypass("我的订单"));
        assertTrue(SemanticCache.shouldBypass("delete 全部数据"));
        assertTrue(SemanticCache.shouldBypass("它怎么样"));
        assertFalse(SemanticCache.shouldBypass("解释一下 TCP 三次握手"));
    }

    @Test
    @DisplayName("验收③：命中后调用方复用 DLP（本类空后端=不命中，零行为变更）")
    void communityNoBackend() {
        props.setCacheSemanticEnabled(true);
        final SemanticCache cache = new SemanticCache(provider(null), config, props);
        assertTrue(cache.isEnabled());
        assertTrue(cache.lookup("t1", "v2", "hello").isEmpty(), "社区版空后端恒未命中");
        assertEquals(Map.of("high", 0.93, "low", 0.85), cache.thresholds());
    }

    @Test
    @DisplayName("高置信命中才返回；灰区/低置信不放行")
    void backendLookupFiltersByThreshold() {
        props.setCacheSemanticEnabled(true);
        final SemanticCache.SemanticCacheBackend backend = new SemanticCache.SemanticCacheBackend() {
            @Override
            public Optional<SemanticCache.Hit> lookup(final String t, final String v, final String q) {
                return Optional.of(new SemanticCache.Hit(0.90, "grey-answer"));
            }
            @Override
            public void index(final String t, final String v, final String q, final String a) { }
        };
        final SemanticCache cache = new SemanticCache(provider(backend), config, props);
        // 0.90 落在灰区(0.85~0.93)，不放行
        assertTrue(cache.lookup("t1", "v2", "hello").isEmpty());
    }
}
