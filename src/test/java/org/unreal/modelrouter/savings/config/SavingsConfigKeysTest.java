package org.unreal.modelrouter.savings.config;

import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.ConfigKey;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.Tier;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * C0.4 配置键常量集合单测。
 *
 * <p>锁定 45 键清单（基线 24 + 新增 13 + 补全 9 − v1.7 撤销 #14 = 45），
 * 杜绝评审 P1-7「配置键静默扩展」复发。</p>
 */
class SavingsConfigKeysTest {

    @Test
    void shouldContainExactly46Keys() {
        assertEquals(46, SavingsConfigKeys.ALL.size(),
                "有效键数应为 46（#14 org-quota.inherit 已撤销、#47 capability-floor.enabled 已登记）");
    }

    @Test
    void shouldHaveThreeTiersWithExpectedCounts() {
        assertEquals(4, countByTier(Tier.A), "A 类（热改逃生闸）应为 4 键（含 #47 capability-floor.enabled）");
        assertEquals(21, countByTier(Tier.B), "B 类（运营参数）应为 21 键");
        assertEquals(21, countByTier(Tier.C), "C 类（冷生效）应为 21 键");
    }

    @Test
    void shouldHaveNoDuplicateKeys() {
        Set<String> fullKeys = new HashSet<>();
        for (ConfigKey key : SavingsConfigKeys.ALL) {
            assertTrue(fullKeys.add(key.fullKey()), "重复键: " + key.fullKey());
        }
        assertEquals(SavingsConfigKeys.ALL.size(), fullKeys.size());
    }

    @Test
    void everyKeyShouldUseUnifiedPrefix() {
        for (ConfigKey key : SavingsConfigKeys.ALL) {
            assertTrue(key.fullKey().startsWith(SavingsConfigKeys.PREFIX),
                    "键未使用统一前缀: " + key.fullKey());
            assertFalse(key.fullKey().contains(".."), "键含空路径段: " + key.fullKey());
        }
    }

    @Test
    void revokedInheritKeyMustNotBeRegistered() {
        assertTrue(SavingsConfigKeys.BY_FULL_KEY.keySet().stream()
                        .noneMatch(k -> k.contains("org-quota.inherit")),
                "#14 org-quota.inherit 已随 T3.2 改判撤销，不得在册");
    }

    @Test
    void runtimeTiersShouldExcludeColdKeys() {
        List<ConfigKey> runtime = SavingsConfigKeys.RUNTIME_TIERS;
        assertEquals(25, runtime.size(), "A+B 热改键应为 25（4+21）");
        assertTrue(runtime.stream().allMatch(k -> k.tier() != Tier.C));
    }

    @Test
    void needsPricingKeysShouldBeMarked() {
        Set<String> pricingKeys = Set.of(
                "fallback.max-fallback-cost-ratio",
                "guard.max-token-inflation",
                "guard.min-payback-turns",
                "guard.min-saving-ratio",
                "governance.chargeback.markup-ratio",
                "governance.price-tag.enabled");
        for (ConfigKey key : SavingsConfigKeys.ALL) {
            String relative = key.fullKey().substring(SavingsConfigKeys.PREFIX.length());
            assertEquals(pricingKeys.contains(relative), key.needsPricing(),
                    "needsPricing 标注不符: " + relative);
        }
    }

    @Test
    void byFullKeyIndexShouldCoverAllKeys() {
        assertEquals(SavingsConfigKeys.ALL.size(), SavingsConfigKeys.BY_FULL_KEY.size());
        for (ConfigKey key : SavingsConfigKeys.ALL) {
            assertSame(key, SavingsConfigKeys.BY_FULL_KEY.get(key.fullKey()));
        }
    }

    private static long countByTier(final Tier tier) {
        return SavingsConfigKeys.ALL.stream().filter(k -> k.tier() == tier).count();
    }
}
