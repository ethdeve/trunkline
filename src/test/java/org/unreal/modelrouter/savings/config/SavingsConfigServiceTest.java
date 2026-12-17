package org.unreal.modelrouter.savings.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.persistence.store.RuntimeConfigStore;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * C0.1 配置服务单测：锁定分层读取、单副本本地覆盖、fail-safe 与 C 类拒绝。
 */
class SavingsConfigServiceTest {

    private SavingsProperties properties;
    private SavingsRuntimeOverride overrides;
    private ObjectProvider<StringRedisTemplate> redisProvider;
    private RuntimeConfigStore store;

    @BeforeEach
    void setUp() {
        properties = new SavingsProperties();
        overrides = new SavingsRuntimeOverride();
        redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(null); // 无 Redis：单副本/纯 OSS 路径
        store = mock(RuntimeConfigStore.class);
        when(store.loadAll()).thenReturn(Map.of());
    }

    /** 单副本服务：replicas=1，无 Redis。 */
    private SavingsConfigService single() {
        return new SavingsConfigService(properties, overrides, redisProvider, 1, false, store);
    }

    @Test
    void shouldReadYmlDefaultsWithoutOverride() {
        SavingsConfigService service = single();
        assertFalse(service.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey()));
        // T1.1：price-guard 静态默认 false（无感上线）；多副本 Redis 故障才 fail-closed 回 true（另测）
        assertFalse(service.getBool(SavingsConfigKeys.FALLBACK_PRICE_GUARD_ENABLED.fullKey()));
        assertEquals("LIVE", service.getEnum(SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey()));
        assertEquals(2, service.getInt(SavingsConfigKeys.FALLBACK_MAX_ATTEMPTS.fullKey()));
        assertEquals(95, service.getInt(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey()));
    }

    @Test
    void overrideShouldWinOverYml() {
        SavingsConfigService service = single();
        service.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true);
        assertTrue(service.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey()));
        service.set(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey(), 80);
        assertEquals(80, service.getInt(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey()));
    }

    @Test
    void killSwitchFailSafeShouldBeHumanOnlyWhenBlank() {
        properties.setKillSwitchFeature(""); // yml 读不到值
        SavingsConfigService service = single();
        // 运行时读不到时不应静默当 LIVE，也不误用 HALTED
        FeatureKillSwitchService killSwitch = new FeatureKillSwitchService(service, mock(SavingsConfigChangeBus.class));
        assertEquals(FeatureKillSwitchService.FeatureState.HUMAN_ONLY, killSwitch.getState());
        assertFalse(killSwitch.isAutomaticAllowed());
    }

    @Test
    void killSwitchShouldAcceptExplicitHalted() {
        SavingsConfigService service = single();
        FeatureKillSwitchService killSwitch = new FeatureKillSwitchService(service, mock(SavingsConfigChangeBus.class));
        killSwitch.setState(FeatureKillSwitchService.FeatureState.HALTED);
        assertEquals(FeatureKillSwitchService.FeatureState.HALTED, killSwitch.getState());
        assertFalse(killSwitch.isAutomaticAllowed());
    }

    @Test
    void multiReplicaRedisFailureShouldFallBackKillSwitchToHumanOnly() {
        SavingsConfigService service = new SavingsConfigService(properties, overrides, redisProvider, 2, true, store);
        FeatureKillSwitchService killSwitch = new FeatureKillSwitchService(service, mock(SavingsConfigChangeBus.class));
        assertEquals(FeatureKillSwitchService.FeatureState.HUMAN_ONLY, killSwitch.getState());
        assertFalse(killSwitch.isAutomaticAllowed());
    }

    @Test
    void coldKeyShouldBeRejectedAtRuntime() {
        SavingsConfigService service = single();
        assertThrows(IllegalArgumentException.class,
                () -> service.set(SavingsConfigKeys.CLASSIFIER.fullKey(), "decision-model"),
                "C 类键不可运行时热改");
    }

    @Test
    void clearOverridesShouldFallBackToYml() {
        SavingsConfigService service = single();
        service.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true);
        assertTrue(service.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey()));
        service.clearOverrides();
        assertFalse(service.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey()));
    }

    @Test
    void multiReplicaWithoutClusterEventsShouldRejectAKey() {
        // replicas=2 + events=false → 写 A 类键应抛 CLUSTER_EVENTS_DISABLED
        SavingsConfigService service = new SavingsConfigService(properties, overrides, redisProvider, 2, false, store);
        assertTrue(service.isMultiReplica());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true));
        assertEquals("CLUSTER_EVENTS_DISABLED", ex.getMessage());
    }

    @Test
    void multiReplicaWithoutRedisShouldFallBackSafeOnRead() {
        // replicas=2 + events=true 但 Redis 不可用 → 读 A 类回落 fail-safe（routing=false）
        SavingsConfigService service = new SavingsConfigService(properties, overrides, redisProvider, 2, true, store);
        assertFalse(service.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey()),
                "多副本 Redis 不可用时 routing 应回落 false（保守）");
        assertTrue(service.getBool(SavingsConfigKeys.FALLBACK_PRICE_GUARD_ENABLED.fullKey()),
                "多副本 Redis 不可用时 price-guard 应回落 true（fail-closed，与静态默认 false 分层）");
    }

    @Test
    void unknownKeyShouldBeRejected() {
        SavingsConfigService service = single();
        assertThrows(IllegalArgumentException.class,
                () -> service.set("trunkline.savings.not.exist", true));
    }

    @Test
    void aKeyAndBKeyShouldPersistToDb() {
        SavingsConfigService service = single();
        service.set(SavingsConfigKeys.ROUTING_ENABLED.fullKey(), true, "admin");
        service.set(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey(), 80, "admin");
        verify(store).save(eq(SavingsConfigKeys.ROUTING_ENABLED.fullKey()), eq("true"), eq("admin"));
        verify(store).save(eq(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey()), eq("80"), eq("admin"));
    }

    @Test
    void dbFailureRejectsHotChange() {
        doThrow(new RuntimeException("db down")).when(store)
                .save(eq(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey()), any(), any());
        SavingsConfigService service = single();
        assertThrows(RuntimeException.class,
                () -> service.set(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey(), 80, "admin"));
        assertEquals(95, service.getInt(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey()),
                "DB 失败后 B 类键内存不得半态生效");
    }

    @Test
    void loadFromDbFillsOverridesAndIgnoresOtherDomains() {
        Map<String, String> rows = Map.of(
                SavingsConfigKeys.ROUTING_ENABLED.fullKey(), "true",
                SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey(), "70",
                "trunkline.assistant.enabled", "true");
        when(store.loadAll()).thenReturn(rows);
        SavingsConfigService service = single();

        service.loadFromDb();

        assertTrue(service.getBool(SavingsConfigKeys.ROUTING_ENABLED.fullKey()));
        assertEquals(70, service.getInt(SavingsConfigKeys.BUDGET_THRESHOLD_PERCENT.fullKey()));
    }

    @Test
    void clearOverridesShouldPurgeDbRows() {
        SavingsConfigService service = single();
        service.clearOverrides();
        verify(store).deleteByPrefix(RuntimeConfigStore.SAVINGS_PREFIX);
    }
}
