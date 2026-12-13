/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.cache;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * S7 语义缓存（T4.9）——相似问题复用答案，双阈值 + 灰区仲裁 + 租户严格分区.
 *
 * <p>embedding 与向量库是企业版能力，OSS 侧只定义<b>契约与判定</b>：
 * {@link SemanticCacheBackend} SPI（社区版空实现恒 empty）；本类负责相似度双阈值仲裁
 * （≥high 直接命中、≤low 不命中、灰区交仲裁器）、不该缓存清单绕过、缓存键按
 * {@code tenant + kbVersion} 严格分区、命中后 DLP 出站扫描由调用方复用
 * {@code CacheHitDlpGuard}（T1.5）。</p>
 *
 * <p>社区版无后端 → 恒未命中（零行为变更）；C 类 cache.semantic.enabled 默认 false。</p>
 *
 * @author Trunkline Team
 */
@Component
public class SemanticCache {

    /** 语义缓存后端 SPI（企业版 embedding + 向量库实现）。 */
    public interface SemanticCacheBackend {
        /** 查最相似条目：[相似度, 答案]；未命中 empty。 */
        Optional<Hit> lookup(String tenantId, String kbVersion, String queryEmbeddingOrText);

        /** 写索引（脱敏后内容由调用方传入）。 */
        void index(String tenantId, String kbVersion, String query, String sanitizedAnswer);
    }

    /** 命中条目。 */
    public record Hit(double similarity, String answer) {
    }

    /** 命中判定三态。 */
    public enum Verdict {
        HIT, MISS, GREY_ZONE
    }

    /** 不该缓存清单（实时/个性化/私有/副作用/短指代）——命中即绕过，返回 0。 */
    private static final List<String> NEVER_CACHE_MARKERS = List.of(
            "实时", "现在", "today", "now", "我的", "my ", "private", "机密", "删除", "delete", "刚才", "它");

    private final ObjectProvider<SemanticCacheBackend> backendProvider;
    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public SemanticCache(final ObjectProvider<SemanticCacheBackend> backendProvider,
                         final SavingsConfigService configService,
                         final SavingsProperties properties) {
        this.backendProvider = backendProvider;
        this.configService = configService;
        this.properties = properties;
    }

    /** 开关（C 类冷生效）；社区版无后端时 lookup 恒 empty。 */
    public boolean isEnabled() {
        return properties.isCacheSemanticEnabled();
    }

    /**
     * 双阈值判定（纯函数）：sim≥high→HIT；sim≤low→MISS；中间→GREY_ZONE（交仲裁）.
     *
     * @param similarity 相似度（0~1）
     * @param high       高阈值
     * @param low        低阈值
     * @return 判定
     */
    public static Verdict verdict(final double similarity, final double high, final double low) {
        if (similarity >= high) {
            return Verdict.HIT;
        }
        if (similarity <= low) {
            return Verdict.MISS;
        }
        return Verdict.GREY_ZONE;
    }

    /** 不该缓存清单判定（纯函数；命中任一标记即绕过，绕过=0）。 */
    public static boolean shouldBypass(final String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        final String lower = query.toLowerCase();
        return NEVER_CACHE_MARKERS.stream().anyMatch(lower::contains);
    }

    /** 缓存键：tenant + kbVersion + query（严格分区，跨租户命中=0）。 */
    public static String cacheKey(final String tenantId, final String kbVersion, final String query) {
        final String tenant = tenantId == null || tenantId.isBlank() ? "default" : tenantId.trim();
        final String version = kbVersion == null || kbVersion.isBlank() ? "v0" : kbVersion.trim();
        return "semcache:" + tenant + ":" + version + ":" + (query == null ? "" : query);
    }

    /** 读取双阈值配置（B 类）。 */
    public Map<String, Double> thresholds() {
        final Map<String, Double> out = new LinkedHashMap<>();
        out.put("high", configService.getDouble(SavingsConfigKeys.CACHE_SEMANTIC_THRESHOLD_HIGH.fullKey()));
        out.put("low", configService.getDouble(SavingsConfigKeys.CACHE_SEMANTIC_THRESHOLD_LOW.fullKey()));
        return out;
    }

    /** 查询语义缓存；社区版/关闭/不该缓存清单命中时恒 empty。 */
    public Optional<Hit> lookup(final String tenantId, final String kbVersion, final String query) {
        if (!isEnabled() || shouldBypass(query)) {
            return Optional.empty();
        }
        final SemanticCacheBackend backend = backendProvider != null
                ? backendProvider.getIfAvailable() : null;
        if (backend == null) {
            return Optional.empty();
        }
        try {
            final Optional<Hit> hit = backend.lookup(tenantId, kbVersion, query);
            final Map<String, Double> th = thresholds();
            if (hit.isPresent() && verdict(hit.get().similarity(), th.get("high"), th.get("low"))
                    == Verdict.HIT) {
                return hit;  // 灰区/MISS 不放行
            }
            return Optional.empty();
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }
}
