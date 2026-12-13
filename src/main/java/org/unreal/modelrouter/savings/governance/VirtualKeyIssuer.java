/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.enterprise.spi.UpstreamKeyResolver;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * G3 虚拟 Key 托管（T2.2）——签发短期凭证 + Redis 黑名单一键吊销.
 *
 * <p>虚拟 Key 明文只在签发时返回一次（{@link VirtualKey#tokenPlain()}），
 * 网关侧只保留其 SHA-256 哈希（复用 {@link ApiKey} 既有认证链）。真实上游凭证
 * 由企业版 {@link UpstreamKeyResolver} 按 {@code upstreamKeyRef} 解析，本类
 * <b>永不接触、永不记录</b>真实明文（日志/审计只带 keyId 与引用）。</p>
 *
 * <p><b>生命周期</b>：签发时写 Redis 键 {@code vk:{tenant}:{keyId}}（值为上游引用，
 * TTL = credit.ttl-hours，B 类）；吊销时写黑名单 {@code vk:blacklist:{keyId}}（TTL 同剩余
 * 有效期），校验先查黑名单——多副本 1s 内一致失效。Redis 未装配 / 异常 fail-closed
 * （{@link #isRevoked} 返回 true，不放行），因密钥安全优先于可用性。</p>
 *
 * <p>TTL 到期后：Redis 键自然消失 → {@link #resolveRef} 返回 empty → 校验不通过（401）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class VirtualKeyIssuer {

    /** 虚拟 Key 记录键前缀：vk:{tenant}:{keyId} → upstreamKeyRef，TTL=有效期。 */
    public static final String KEY_PREFIX = "savings:vk:";
    /** 吊销黑名单前缀：vk:blacklist:{keyId}，TTL=剩余有效期。 */
    public static final String BLACKLIST_PREFIX = "savings:vk:blacklist:";

    private final ObjectProvider<ReactiveStringRedisTemplate> redisProvider;
    private final ObjectProvider<UpstreamKeyResolver> resolverProvider;
    private final ObjectProvider<SecurityAuditService> auditProvider;
    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public VirtualKeyIssuer(final ObjectProvider<ReactiveStringRedisTemplate> redisProvider,
                            final ObjectProvider<UpstreamKeyResolver> resolverProvider,
                            final ObjectProvider<SecurityAuditService> auditProvider,
                            final SavingsConfigService configService,
                            final SavingsProperties properties) {
        this.redisProvider = redisProvider;
        this.resolverProvider = resolverProvider;
        this.auditProvider = auditProvider;
        this.configService = configService;
        this.properties = properties;
    }

    /**
     * 签发一枚虚拟 Key（明文只在此返回一次）.
     *
     * @param tenantId       归属租户
     * @param upstreamKeyRef 上游真实 Key 引用（非明文）
     * @return 虚拟 Key；ttlHours&lt;=0 时返回 empty（不签发永久凭证）
     */
    public Optional<VirtualKey> issue(final String tenantId, final String upstreamKeyRef) {
        final int ttlHours = ttlHours();
        if (ttlHours <= 0 || upstreamKeyRef == null || upstreamKeyRef.isBlank()) {
            return Optional.empty();
        }
        final String safeTenant = tenantId == null || tenantId.isBlank() ? "default" : tenantId.trim();
        final String keyId = java.util.UUID.randomUUID().toString();
        final String token = ApiKey.generateApiKey("vk-", 40);
        final Instant expiresAt = Instant.now().plusSeconds((long) ttlHours * 3600L);
        final ReactiveStringRedisTemplate redis = redis();
        if (redis == null) {
            // fail-closed：无 Redis 无法做吊销，拒绝签发
            return Optional.empty();
        }
        try {
            redis.opsForValue().set(recordKey(safeTenant, keyId), upstreamKeyRef,
                    Duration.ofHours(ttlHours)).block(Duration.ofSeconds(2));
        } catch (final RuntimeException e) {
            log.warn("G3 虚拟 Key 签发失败（fail-closed）: {}", e.toString());
            return Optional.empty();
        }
        audit("VK_ISSUED", keyId, safeTenant, upstreamKeyRef, "签发生效 " + ttlHours + "h");
        return Optional.of(new VirtualKey(keyId, safeTenant, upstreamKeyRef, expiresAt, token));
    }

    /**
     * 校验虚拟 Key 是否有效：未被吊销 + 记录仍在（未过期）.
     *
     * @param tenantId 租户
     * @param keyId    虚拟 Key ID
     * @return true 有效
     */
    public boolean isValid(final String tenantId, final String keyId) {
        if (keyId == null || keyId.isBlank() || isRevoked(keyId)) {
            return false;
        }
        final ReactiveStringRedisTemplate redis = redis();
        if (redis == null) {
            return false;
        }
        try {
            final Boolean exists = redis.hasKey(recordKey(
                    tenantId == null ? "default" : tenantId.trim(), keyId))
                    .block(Duration.ofSeconds(2));
            return Boolean.TRUE.equals(exists);
        } catch (final RuntimeException e) {
            log.warn("G3 虚拟 Key 校验失败（fail-closed）: {}", e.toString());
            return false;
        }
    }

    /**
     * 一键吊销：写黑名单（fail-closed；Redis 不可用时返回 false 须人工介入）.
     *
     * @param tenantId 租户
     * @param keyId    虚拟 Key ID
     * @return 是否成功写入黑名单
     */
    public boolean revoke(final String tenantId, final String keyId) {
        if (keyId == null || keyId.isBlank()) {
            return false;
        }
        final ReactiveStringRedisTemplate redis = redis();
        if (redis == null) {
            return false;
        }
        final long ttlSeconds = Math.max(1, (long) ttlHours() * 3600L);
        try {
            redis.opsForValue().set(BLACKLIST_PREFIX + keyId, "1",
                    Duration.ofSeconds(ttlSeconds)).block(Duration.ofSeconds(2));
            audit("VK_REVOKED", keyId, tenantId, null, "一键吊销");
            return true;
        } catch (final RuntimeException e) {
            log.warn("G3 虚拟 Key 吊销失败: {}", e.toString());
            return false;
        }
    }

    /** 是否命中黑名单（fail-closed：查询异常视为已吊销）。 */
    public boolean isRevoked(final String keyId) {
        final ReactiveStringRedisTemplate redis = redis();
        if (redis == null || keyId == null || keyId.isBlank()) {
            return redis == null;
        }
        try {
            final Boolean revoked = redis.hasKey(BLACKLIST_PREFIX + keyId)
                    .block(Duration.ofSeconds(2));
            return !Boolean.FALSE.equals(revoked);
        } catch (final RuntimeException e) {
            log.warn("G3 虚拟 Key 黑名单查询失败（fail-closed）: {}", e.toString());
            return true;
        }
    }

    /**
     * 解析上游真实 Key（企业版 KMS）；社区版兜底 / 无引用 → empty（fail-closed）.
     * 明文只在返回值中瞬时存在，调用方用完即弃，禁止日志打印。
     */
    public Optional<String> resolveUpstreamKey(final String upstreamKeyRef) {
        if (upstreamKeyRef == null || upstreamKeyRef.isBlank()) {
            return Optional.empty();
        }
        final UpstreamKeyResolver resolver = resolverProvider != null
                ? resolverProvider.getIfAvailable() : null;
        if (resolver == null) {
            return Optional.empty();
        }
        try {
            return resolver.resolve(upstreamKeyRef);
        } catch (final RuntimeException e) {
            log.warn("G3 上游 Key 解析失败（fail-closed）: {}", e.toString());
            return Optional.empty();
        }
    }

    /** 读取上游引用（校验通过后由认证链取用；TTL 到期/未签发返回 empty）。 */
    public Optional<String> resolveRef(final String tenantId, final String keyId) {
        final ReactiveStringRedisTemplate redis = redis();
        if (redis == null || keyId == null || keyId.isBlank()) {
            return Optional.empty();
        }
        try {
            final String ref = redis.opsForValue().get(recordKey(
                    tenantId == null ? "default" : tenantId.trim(), keyId))
                    .block(Duration.ofSeconds(2));
            return ref == null || ref.isBlank() ? Optional.empty() : Optional.of(ref);
        } catch (final RuntimeException e) {
            log.warn("G3 虚拟 Key 引用读取失败（fail-closed）: {}", e.toString());
            return Optional.empty();
        }
    }

    /** TTL 小时（B 类 credit.ttl-hours，C0 45 键 #12）。 */
    public int ttlHours() {
        return configService.getInt(SavingsConfigKeys.CREDIT_TTL_HOURS.fullKey());
    }

    private ReactiveStringRedisTemplate redis() {
        return redisProvider != null ? redisProvider.getIfAvailable() : null;
    }

    private static String recordKey(final String tenantId, final String keyId) {
        return KEY_PREFIX + tenantId.replaceAll("[:\\s]", "_") + ":" + keyId;
    }

    /** 审计只带动作/ID/引用，绝不携带明文 token 或上游真实 Key。 */
    private void audit(final String action, final String keyId, final String tenantId,
                       final String upstreamKeyRef, final String detail) {
        final SecurityAuditService audit = auditProvider != null
                ? auditProvider.getIfAvailable() : null;
        if (audit == null) {
            return;
        }
        try {
            final java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("action", action);
            data.put("keyId", keyId);
            data.put("tenantId", tenantId);
            data.put("upstreamKeyRef", upstreamKeyRef);
            audit.recordEvent(SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(action)
                    .resource(keyId)
                    .details(detail)
                    .additionalData(data)
                    .success(true)
                    .build()).subscribe(v -> { }, e -> log.debug("G3 审计写入失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.debug("G3 审计跳过: {}", e.toString());
        }
    }

    /** 虚拟 Key 值对象：token 明文仅签发时返回一次，其余字段可安全流转。 */
    public record VirtualKey(String keyId, String tenantId, String upstreamKeyRef,
                             Instant expiresAt, String tokenPlain) {
    }
}
