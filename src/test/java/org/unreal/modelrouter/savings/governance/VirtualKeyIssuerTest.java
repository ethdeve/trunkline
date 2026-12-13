package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.enterprise.spi.UpstreamKeyResolver;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * T2.2 G3 虚拟 Key 托管测试（验收①②③）.
 */
@DisplayName("T2.2 虚拟 Key 托管测试")
class VirtualKeyIssuerTest {

    private static final String REAL_KEY = "sk-ant-SUPER-SECRET-REAL-KEY-12345";

    private SavingsConfigService configService;
    private SecurityAuditService audit;
    private Map<String, String> store;
    private Map<String, String> blacklist;
    private ReactiveStringRedisTemplate redis;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T value) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final SavingsProperties properties = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        configService = new SavingsConfigService(properties, new SavingsRuntimeOverride(),
                noRedis, 1, false);

        store = new ConcurrentHashMap<>();
        blacklist = new ConcurrentHashMap<>();
        redis = mock(ReactiveStringRedisTemplate.class);
        final ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        lenient().when(redis.opsForValue()).thenReturn(ops);

        // set(key, value, ttl) → 写内存 store 或 blacklist
        lenient().when(ops.set(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> {
                    final String k = inv.getArgument(0);
                    final String v = inv.getArgument(1);
                    if (k.startsWith(VirtualKeyIssuer.BLACKLIST_PREFIX)) {
                        blacklist.put(k, v);
                    } else {
                        store.put(k, v);
                    }
                    return Mono.just(true);
                });
        lenient().when(ops.get(anyString()))
                .thenAnswer(inv -> Mono.justOrEmpty(store.get(inv.getArgument(0))));
        // hasKey：黑名单与记录分别判定
        lenient().when(redis.hasKey(anyString()))
                .thenAnswer(inv -> {
                    final String k = inv.getArgument(0);
                    final boolean present = k.startsWith(VirtualKeyIssuer.BLACKLIST_PREFIX)
                            ? blacklist.containsKey(k) : store.containsKey(k);
                    return Mono.just(present);
                });
        audit = mock(SecurityAuditService.class);
        lenient().when(audit.recordEvent(any(SecurityAuditEvent.class))).thenReturn(Mono.empty());
    }

    private VirtualKeyIssuer issuer(final UpstreamKeyResolver resolver) {
        return new VirtualKeyIssuer(provider(redis), provider(resolver), provider(audit),
                configService, new SavingsProperties());
    }

    @Test
    @DisplayName("签发：明文只返回一次，记录只存引用（验收③前半）")
    void issueReturnsPlainOnceAndStoresRef() {
        final VirtualKeyIssuer issuer = issuer(ref -> Optional.of(REAL_KEY));
        final Optional<VirtualKeyIssuer.VirtualKey> issued =
                issuer.issue("tenant-a", "kms://provider/alias/v1");

        assertTrue(issued.isPresent());
        final VirtualKeyIssuer.VirtualKey vk = issued.get();
        assertTrue(vk.tokenPlain().startsWith("vk-"));
        assertNotNull(vk.expiresAt());
        assertTrue(vk.expiresAt().isAfter(Instant.now()));
        assertTrue(store.values().stream().noneMatch(v -> v.contains(REAL_KEY)),
                "存储中不得有上游真实 Key 明文");
        assertTrue(store.containsValue("kms://provider/alias/v1"));
        // 审计中的 details/additionalData 也不得出现真实 Key
        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        final String auditText = String.valueOf(captor.getValue().getAdditionalData())
                + String.valueOf(captor.getValue().getDetails());
        assertFalse(auditText.contains(REAL_KEY), "审计中不得有上游真实 Key 明文");
    }

    @Test
    @DisplayName("校验：正常有效记录可解析上游 Key，社区版无解析器 fail-closed")
    void validKeyResolvesUpstream() {
        final VirtualKeyIssuer community = issuer(ref -> Optional.empty());
        final VirtualKeyIssuer.VirtualKey vk = community.issue("tenant-a", "kms://provider/alias/v1").orElseThrow();

        assertTrue(community.isValid("tenant-a", vk.keyId()));
        assertEquals(Optional.empty(), community.resolveUpstreamKey(vk.upstreamKeyRef()),
                "社区版无 KMS → 解析为空 → fail-closed");

        final VirtualKeyIssuer enterprise = issuer(ref -> Optional.of(REAL_KEY));
        assertEquals(Optional.of(REAL_KEY), enterprise.resolveUpstreamKey(vk.upstreamKeyRef()));
    }

    @Test
    @DisplayName("验收①：TTL 到期（记录消失）→ 校验不通过 → 401")
    void expiredKeyIsInvalid() {
        final VirtualKeyIssuer issuer = issuer(ref -> Optional.of(REAL_KEY));
        final VirtualKeyIssuer.VirtualKey vk = issuer.issue("tenant-a", "kms://provider/alias/v1").orElseThrow();
        assertTrue(issuer.isValid("tenant-a", vk.keyId()));

        // 模拟 TTL 到期：记录自然消失
        store.clear();

        assertFalse(issuer.isValid("tenant-a", vk.keyId()), "TTL 到期后记录消失，应判无效");
        assertEquals(Optional.empty(), issuer.resolveRef("tenant-a", vk.keyId()));
    }

    @Test
    @DisplayName("验收②：吊销后写黑名单 → 立即失效（多副本共享 Redis）")
    void revokedKeyInvalidWithinOneSecond() {
        final VirtualKeyIssuer issuer = issuer(ref -> Optional.of(REAL_KEY));
        final VirtualKeyIssuer.VirtualKey vk = issuer.issue("tenant-a", "kms://provider/alias/v1").orElseThrow();
        assertTrue(issuer.isValid("tenant-a", vk.keyId()));

        assertTrue(issuer.revoke("tenant-a", vk.keyId()));
        assertTrue(issuer.isRevoked(vk.keyId()));
        assertFalse(issuer.isValid("tenant-a", vk.keyId()), "吊销后应立即失效");
    }

    @Test
    @DisplayName("验收②：无 Redis 时校验/吊销 fail-closed（不放行）")
    void noRedisFailsClosed() {
        final VirtualKeyIssuer issuer = new VirtualKeyIssuer(provider(null),
                provider(ref -> Optional.of(REAL_KEY)), provider(audit), configService,
                new SavingsProperties());
        assertFalse(issuer.isValid("tenant-a", "vk-any"));
        assertTrue(issuer.isRevoked("vk-any"), "无 Redis → 视为已吊销（fail-closed）");
        assertFalse(issuer.revoke("tenant-a", "vk-any"));
        assertTrue(issuer.issue("tenant-a", "kms://x").isEmpty(), "无 Redis 拒绝签发");
    }

    @Test
    @DisplayName("验收③：审计与异常均不泄漏上游真实 Key 明文")
    void auditNeverLeaksRealKey() {
        final VirtualKeyIssuer issuer = issuer(ref -> {
            throw new IllegalStateException("KMS down with " + REAL_KEY);
        });
        // 解析器抛异常 → fail-closed，且异常消息含明文也不能进日志对象
        assertEquals(Optional.empty(), issuer.resolveUpstreamKey("kms://provider/alias/v1"));

        issuer.issue("tenant-a", "kms://provider/alias/v1");
        final ArgumentCaptor<SecurityAuditEvent> captor = ArgumentCaptor.forClass(SecurityAuditEvent.class);
        verify(audit).recordEvent(captor.capture());
        final SecurityAuditEvent event = captor.getValue();
        assertEquals("SYSTEM_MAINTENANCE", event.getEventType());
        final String serialized = String.valueOf(event.getAdditionalData());
        assertFalse(serialized.contains(REAL_KEY), "审计 additionalData 不得含真实 Key");
        assertFalse(String.valueOf(event.getDetails()).contains(REAL_KEY), "审计 details 不得含真实 Key");
    }

    @Test
    @DisplayName("ApiKey.generateApiKey 生成的虚拟 Key 带 vk- 前缀")
    void generatedTokenHasPrefix() {
        assertTrue(ApiKey.generateApiKey("vk-", 40).startsWith("vk-"));
    }
}
