/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.authentication.impl.DefaultJwtTokenValidator;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.persistence.jpa.entity.JwtAccountEntity;
import org.unreal.modelrouter.persistence.jpa.entity.SlaBootstrapTokenEntity;
import org.unreal.modelrouter.persistence.jpa.entity.SlaRefreshTokenEntity;
import org.unreal.modelrouter.persistence.jpa.entity.SlaServiceAccountEntity;
import org.unreal.modelrouter.persistence.jpa.repository.JwtAccountRepository;
import org.unreal.modelrouter.persistence.jpa.repository.SlaBootstrapTokenRepository;
import org.unreal.modelrouter.persistence.jpa.repository.SlaRefreshTokenRepository;
import org.unreal.modelrouter.persistence.jpa.repository.SlaServiceAccountRepository;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SLA 接入凭据服务（P17，上游 3.9.1 issue #1174 移植）。
 *
 * <p>外部机器主体用一次性接入令牌换 JWT + 长期 refresh 凭据，全程没有密码、没有用户名。
 * bootstrap/refresh 两条端点匿名可达（调用方此时没有任何凭据），因此安全性落在四处：
 * 令牌只存 SHA-256 摘要、一次性（条件 UPDATE 兜并发双花）、默认 15 分钟且可绑来源 IP、
 * refresh 可吊销且有 365 天绝对上限。</p>
 *
 * <p><b>为什么不复用 API Key</b>：API Key 映射的是 {@code ROLE_<服务类型>}，只服务 {@code /v1/**}；
 * 控制面 {@code /api/**} 按固定角色矩阵判定，API Key 调过来必然 403。两个面的判权语义不同。</p>
 *
 * <p><b>社区版边界</b>：只支持 {@code SLA_READONLY} 只读模板；管理端签发/吊销 API 暂不开放，
 * 服务账号与令牌由后续统一 API 写入本服务的三张表。</p>
 */
@Slf4j
@Service
public class SlaAccessService {

    /** 机器账号在 jwt_accounts 中的主体前缀。 */
    public static final String SUBJECT_PREFIX = "sla:";

    /** 唯一支持的固定角色模板。 */
    public static final String ROLE_READONLY = "SLA_READONLY";

    /** 一次性令牌默认有效期与上限。 */
    static final Duration BOOTSTRAP_TTL = Duration.ofMinutes(15);
    static final Duration MAX_BOOTSTRAP_TTL = Duration.ofMinutes(60);

    /** refresh 滚动有效期与绝对上限。 */
    static final Duration REFRESH_TTL = Duration.ofDays(90);
    static final Duration REFRESH_ABSOLUTE_TTL = Duration.ofDays(365);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SlaServiceAccountRepository accountRepository;
    private final SlaBootstrapTokenRepository bootstrapTokenRepository;
    private final SlaRefreshTokenRepository refreshTokenRepository;
    private final JwtAccountRepository jwtAccountRepository;
    private final ObjectProvider<DefaultJwtTokenValidator> tokenValidatorProvider;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public SlaAccessService(final SlaServiceAccountRepository accountRepository,
                            final SlaBootstrapTokenRepository bootstrapTokenRepository,
                            final SlaRefreshTokenRepository refreshTokenRepository,
                            final JwtAccountRepository jwtAccountRepository,
                            final ObjectProvider<DefaultJwtTokenValidator> tokenValidatorProvider,
                            final SecurityAuditService securityAuditService,
                            final ObjectMapper objectMapper) {
        this.accountRepository = accountRepository;
        this.bootstrapTokenRepository = bootstrapTokenRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.jwtAccountRepository = jwtAccountRepository;
        this.tokenValidatorProvider = tokenValidatorProvider;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    /** bootstrap 响应：访问令牌与 refresh 明文只在这里返回一次。 */
    public record BootstrapResult(String accessToken, String refreshToken,
                                  LocalDateTime expiresAt, String accountId) {
    }

    /** refresh 响应。 */
    public record RefreshResult(String accessToken, LocalDateTime expiresAt, String accountId) {
    }

    /**
     * 用一次性令牌换访问令牌与 refresh 凭据。
     *
     * <p>不使用 {@code @Transactional}：本方法返回 Mono，注解只包住组装阶段、包不住订阅后的真实写入。
     * 一次性语义由 {@code markUsed} 的条件 UPDATE 保证，失败方统一按「令牌已被使用」拒绝。</p>
     */
    public Mono<BootstrapResult> bootstrap(final String rawToken, final String clientIp) {
        return Mono.fromCallable(() -> {
            final LocalDateTime now = LocalDateTime.now();
            final String hash = sha256(rawToken);
            final SlaBootstrapTokenEntity row = bootstrapTokenRepository.findByTokenHash(hash)
                    .filter(token -> token.getUsedAt() == null)
                    .filter(token -> token.getRevokedAt() == null)
                    .filter(token -> !now.isAfter(token.getExpiresAt()))
                    .filter(token -> token.getAllowedIp() == null
                            || token.getAllowedIp().isBlank()
                            || token.getAllowedIp().equals(clientIp))
                    .orElseThrow(() -> ApiException.of("TOKEN_REQUIRED", "SLA 接入令牌无效或已过期"));

            final SlaServiceAccountEntity account = accountRepository.findById(row.getAccountId())
                    .filter(acc -> Boolean.TRUE.equals(acc.getEnabled()))
                    .orElseThrow(() -> ApiException.of("TOKEN_REQUIRED", "SLA 服务账号不存在或已禁用"));

            if (!ROLE_READONLY.equals(account.getRoleTemplate())) {
                throw ApiException.of("TOKEN_REQUIRED", "不支持的 SLA 角色模板");
            }

            if (bootstrapTokenRepository.markUsed(row.getTokenId(), now) == 0) {
                throw ApiException.of("TOKEN_REQUIRED", "SLA 接入令牌已被使用");
            }
            ensureJwtAccount(account);

            final String accessToken = generateToken(account);
            final CreatedRefresh refresh = createRefreshToken(account, clientIp, now);
            emitAudit("SLA_BOOTSTRAP_CONSUMED", account.getAccountId(), clientIp);
            account.setLastSeenAt(now);
            accountRepository.save(account);
            return new BootstrapResult(accessToken, refresh.rawToken(),
                    refresh.entity().getExpiresAt(), account.getAccountId());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 用 refresh 凭据换新的访问令牌。
     *
     * <p>滚动续期，但不得超过 {@code absoluteExpiresAt}；越过绝对上限必须重新签发接入令牌。</p>
     */
    public Mono<RefreshResult> refresh(final String rawRefreshToken, final String clientIp) {
        return Mono.fromCallable(() -> {
            final LocalDateTime now = LocalDateTime.now();
            final SlaRefreshTokenEntity row = refreshTokenRepository.findByTokenHash(sha256(rawRefreshToken))
                    .filter(token -> token.getRevokedAt() == null)
                    .filter(token -> !now.isAfter(token.getExpiresAt()))
                    .filter(token -> token.getAbsoluteExpiresAt() == null
                            || !now.isAfter(token.getAbsoluteExpiresAt()))
                    .orElseThrow(() -> ApiException.of("TOKEN_REQUIRED", "SLA 刷新凭据无效或已过期"));

            final SlaServiceAccountEntity account = accountRepository.findById(row.getAccountId())
                    .filter(acc -> Boolean.TRUE.equals(acc.getEnabled()))
                    .orElseThrow(() -> ApiException.of("TOKEN_REQUIRED", "SLA 服务账号不存在或已禁用"));

            final String accessToken = generateToken(account);
            final LocalDateTime nextExpiry = now.plus(REFRESH_TTL);
            final LocalDateTime absolute = row.getAbsoluteExpiresAt() != null
                    ? row.getAbsoluteExpiresAt() : now.plus(REFRESH_ABSOLUTE_TTL);
            row.setExpiresAt(nextExpiry.isAfter(absolute) ? absolute : nextExpiry);
            row.setAbsoluteExpiresAt(absolute);
            row.setLastUsedAt(now);
            row.setClientIp(clientIp);
            refreshTokenRepository.save(row);
            emitAudit("SLA_REFRESH", account.getAccountId(), clientIp);
            return new RefreshResult(accessToken, row.getExpiresAt(), account.getAccountId());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /** 为机器主体建本地账号，使既有的 AccountStatusGuard 能校验其状态。 */
    private void ensureJwtAccount(final SlaServiceAccountEntity account) {
        final String subject = subjectOf(account);
        if (jwtAccountRepository.findByUsername(subject).isPresent()) {
            return;
        }
        try {
            final JwtAccountEntity entity = JwtAccountEntity.builder()
                    .username(subject)
                    .password(UUID.randomUUID().toString())
                    .roles(objectMapper.writeValueAsString(List.of(ROLE_READONLY)))
                    .name(account.getName())
                    .enabled(true)
                    .build();
            jwtAccountRepository.save(entity);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 SLA 机器账号", e);
        }
    }

    private String generateToken(final SlaServiceAccountEntity account) {
        final DefaultJwtTokenValidator validator = tokenValidatorProvider.getIfAvailable();
        if (validator == null) {
            throw new IllegalStateException("JWT 签发服务不可用");
        }
        return validator.generateToken(subjectOf(account), List.of(ROLE_READONLY), Map.of());
    }

    private record CreatedRefresh(String rawToken, SlaRefreshTokenEntity entity) {
    }

    private CreatedRefresh createRefreshToken(final SlaServiceAccountEntity account,
                                              final String clientIp,
                                              final LocalDateTime now) {
        final String raw = randomToken();
        final SlaRefreshTokenEntity entity = SlaRefreshTokenEntity.builder()
                .tokenId(UUID.randomUUID().toString())
                .accountId(account.getAccountId())
                .tokenHash(sha256(raw))
                .issuedAt(now)
                .expiresAt(now.plus(REFRESH_TTL))
                .absoluteExpiresAt(now.plus(REFRESH_ABSOLUTE_TTL))
                .clientIp(clientIp)
                .build();
        refreshTokenRepository.save(entity);
        return new CreatedRefresh(raw, entity);
    }

    private static String subjectOf(final SlaServiceAccountEntity account) {
        return SUBJECT_PREFIX + account.getName();
    }

    private static String randomToken() {
        final byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(final String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.of("TOKEN_REQUIRED", "缺少 SLA 凭据");
        }
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private void emitAudit(final String eventType, final String accountId, final String clientIp) {
        try {
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .eventType(eventType)
                    .userId(SUBJECT_PREFIX + accountId)
                    .clientIp(clientIp)
                    .resource("sla-access")
                    .action(eventType)
                    .success(true)
                    .additionalData(Map.of("accountId", accountId))
                    .build();
            securityAuditService.recordEvent(event).subscribe(
                    v -> log.debug("{} 审计已记录: accountId={}", eventType, accountId),
                    e -> log.warn("记录 {} 审计失败: {}", eventType, e.getMessage()));
        } catch (Exception e) {
            log.warn("发送 {} 审计异常: {}", eventType, e.getMessage());
        }
    }
}
