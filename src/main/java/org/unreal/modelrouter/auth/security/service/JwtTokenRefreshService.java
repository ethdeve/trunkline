package org.unreal.modelrouter.auth.security.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.common.dto.JwtTokenInfo;
import org.unreal.modelrouter.common.dto.TokenStatus;
import org.unreal.modelrouter.common.exception.AuthenticationException;
import org.unreal.modelrouter.auth.security.authentication.JwtTokenValidator;
import org.unreal.modelrouter.auth.security.config.properties.SecurityProperties;
import org.unreal.modelrouter.common.util.TokenHashUtils;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JWT令牌刷新服务
 * 提供令牌刷新和黑名单管理功能
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "trunkline.security.jwt.enabled", havingValue = "true")
public class JwtTokenRefreshService {
    
    private final JwtTokenValidator jwtTokenValidator;
    private final SecurityProperties securityProperties;
    
    // 可选的持久化服务（当启用时自动注入）
    @Autowired(required = false)
    private JwtPersistenceService jwtPersistenceService;
    
    @Autowired(required = false)
    private JwtBlacklistService jwtBlacklistService;
    
    @Autowired(required = false)
    private JwtTokenLifecycleService jwtTokenLifecycleService;
    
    // 审计服务（用于记录JWT操作）
    @Autowired(required = false)
    private ExtendedSecurityAuditService auditService;
    
    // 内存黑名单缓存（当Redis不可用时的备选方案）
    private final Map<String, Long> memoryBlacklist = new ConcurrentHashMap<>();
    
    /**
     * 刷新JWT令牌
     * @param currentToken 当前的JWT令牌
     * @return 新的JWT令牌
     */
    public Mono<String> refreshToken(final String currentToken) {
        return refreshToken(currentToken, null, null);
    }
    
    /**
     * 刷新JWT令牌（带上下文信息用于审计）
     * @param currentToken 当前的JWT令牌
     * @param ipAddress IP地址
     * @param userAgent 用户代理
     * @return 新的JWT令牌
     */
    public Mono<String> refreshToken(final String currentToken, final String ipAddress, final String userAgent) {
        if (currentToken == null || currentToken.trim().isEmpty()) {
            return Mono.error(new AuthenticationException("当前令牌不能为空", "TOKEN_REQUIRED"));
        }
        
        log.debug("开始刷新JWT令牌");
        
        return jwtTokenValidator.extractUserId(currentToken)
            .flatMap(userId -> 
                jwtTokenValidator.refreshToken(currentToken)
                    .flatMap(newToken -> {
                        // 记录审计日志
                        Mono<Void> auditMono = Mono.empty();
                        if (auditService != null) {
                            String oldTokenId = TokenHashUtils.hashToken(currentToken);
                            String newTokenId = TokenHashUtils.hashToken(newToken);
                            auditMono = auditService.auditTokenRefreshed(userId, oldTokenId, newTokenId, ipAddress)
                                .onErrorResume(ex -> {
                                    log.warn("记录令牌刷新审计失败: {}", ex.getMessage());
                                    return Mono.empty();
                                });
                        }
                        
                        // 如果启用了持久化，保存新令牌并撤销旧令牌
                        Mono<Void> persistMono = Mono.empty();
                        if (jwtPersistenceService != null) {
                            persistMono = saveTokenOnRefresh(currentToken, newToken);
                        }
                        
                        return Mono.when(auditMono, persistMono).thenReturn(newToken);
                    })
            )
            .doOnSuccess(newToken -> log.debug("JWT令牌刷新成功"))
            .doOnError(error -> {
                log.warn("JWT令牌刷新失败: {}", error.getMessage());
                // 记录失败的审计日志
                if (auditService != null) {
                    jwtTokenValidator.extractUserId(currentToken)
                        .flatMap(userId -> {
                            String tokenId = TokenHashUtils.hashToken(currentToken);
                            return auditService.auditTokenValidated(userId, tokenId, false, ipAddress);
                        })
                        .onErrorResume(ex -> {
                            log.warn("记录令牌验证失败审计失败: {}", ex.getMessage());
                            return Mono.empty();
                        })
                        .subscribe();
                }
            });
    }
    
    /**
     * 提取令牌的主体（用户名），用于刷新前的归属校验。
     *
     * <p>P0-L 安全修复（漏洞 3）：刷新端点从请求体取待刷新的令牌，必须先确认
     * 该令牌属于当前认证主体，否则任何已认证用户都能把别人的令牌刷新成自己的
     * （实测：USER 刷出 roles=[ADMIN,USER] 的令牌，属于权限提升）。
     *
     * @param token 待刷新的令牌
     * @return 令牌主体；无法解析时返回空字符串（由归属校验判为 INVALID_TOKEN）
     */
    public Mono<String> subjectOf(final String token) {
        if (token == null || token.trim().isEmpty()) {
            return Mono.just("");
        }
        return jwtTokenValidator.extractUserId(token)
                .onErrorReturn("");
    }

    /**
     * 撤销JWT令牌（加入黑名单）
     * @param token 要撤销的JWT令牌
     * @return 操作结果
     */
    public Mono<Void> revokeToken(final String token) {
        return revokeToken(token, "Manual revocation", "system");
    }
    
    /**
     * 撤销JWT令牌（加入黑名单）
     * @param token 要撤销的JWT令牌
     * @param reason 撤销原因
     * @param revokedBy 撤销者
     * @return 操作结果
     */
    public Mono<Void> revokeToken(final String token, final String reason, final String revokedBy) {
        if (token == null || token.trim().isEmpty()) {
            return Mono.error(new AuthenticationException("令牌不能为空", "TOKEN_REQUIRED"));
        }
        
        log.debug("开始撤销JWT令牌");
        
        return jwtTokenValidator.extractUserId(token)
            .flatMap(userId -> 
                jwtTokenValidator.blacklistToken(token)
                    .then(updateTokenStatusOnRevoke(token, reason, revokedBy))
                    .then(recordTokenRevokeAudit(userId, token, reason, revokedBy))
            )
            .doOnSuccess(v -> {
                log.debug("JWT令牌撤销成功");
                // 同时加入内存黑名单作为备选
                addToMemoryBlacklist(token);
            })
            .doOnError(error -> {
                log.warn("JWT令牌撤销失败: {}", error.getMessage());
                // Redis失败时至少加入内存黑名单
                addToMemoryBlacklist(token);
            })
            .onErrorResume(ex -> {
                // 即使Redis操作失败，也认为撤销成功（因为已加入内存黑名单）
                return Mono.empty();
            });
    }
    
    /**
     * 记录令牌撤销审计日志
     */
    private Mono<Void> recordTokenRevokeAudit(
            final String userId, final String token,
            final String reason, final String revokedBy) {
        if (auditService == null) {
            return Mono.empty();
        }
        
        String tokenId = TokenHashUtils.hashToken(token);
        return auditService.auditTokenRevoked(userId, tokenId, reason, revokedBy)
            .onErrorResume(ex -> {
                log.warn("记录令牌撤销审计失败: {}", ex.getMessage());
                return Mono.empty();
            });
    }
    
    /**
     * 检查令牌是否有效（未被撤销且未过期）
     * @param token JWT令牌
     * @return 令牌是否有效
     */
    public Mono<Boolean> isTokenValid(final String token) {
        if (token == null || token.trim().isEmpty()) {
            return Mono.just(false);
        }
        
        // 首先检查内存黑名单
        if (isInMemoryBlacklist(token)) {
            return Mono.just(false);
        }
        
        // 如果启用了持久化，检查持久化状态
        if (jwtPersistenceService != null) {
            String tokenHash = TokenHashUtils.hashToken(token);
            return jwtPersistenceService.findByTokenHash(tokenHash)
                .map(tokenInfo -> {
                    // 检查令牌状态
                    if (tokenInfo.getStatus() == TokenStatus.REVOKED) {
                        return false;
                    }
                    if (tokenInfo.getStatus() == TokenStatus.EXPIRED) {
                        return false;
                    }
                    // 检查是否过期
                    if (tokenInfo.getExpiresAt() != null 
                    && tokenInfo.getExpiresAt().isBefore(LocalDateTime.now())) {
                        return false;
                    }
                    return true;
                })
                .switchIfEmpty(Mono.defer(() -> {
                    // 如果持久化中没有找到，检查Redis黑名单
                    return jwtTokenValidator.isTokenBlacklisted(token)
                        .map(isBlacklisted -> !isBlacklisted);
                }))
                .onErrorResume(ex -> {
                    // 出错时与 DefaultJwtTokenValidator 的黑名单降级口径保持一致：
                    // blacklistFailClosedWhenUnavailable=true → 视为无效（fail-closed）；
                    // false → 保持可用性优先的历史行为（issue #76/#118），不再硬编码放行。
                    log.warn("令牌有效性检查异常，按黑名单降级口径处理: {}", ex.getMessage());
                    return Mono.just(!securityProperties.getJwt().isBlacklistFailClosedWhenUnavailable());
                });
        }

        // 然后检查Redis黑名单
        return jwtTokenValidator.isTokenBlacklisted(token)
            .map(isBlacklisted -> !isBlacklisted)
            .onErrorResume(ex -> {
                // 与上一分支同口径：降级期间按配置决定放行或拒绝，不硬编码 fail-open。
                log.warn("Redis黑名单检查异常，按黑名单降级口径处理: {}", ex.getMessage());
                return Mono.just(!securityProperties.getJwt().isBlacklistFailClosedWhenUnavailable());
            });
    }
    
    /**
     * 批量撤销令牌
     * @param tokens 要撤销的令牌列表
     * @return 操作结果
     */
    public Mono<Void> revokeTokens(final List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return Mono.empty();
        }
        
        log.debug("开始批量撤销{}个JWT令牌", tokens.size());

        // C5: 原 parallelStream + fire-and-forget subscribe 存在并发隐患
        // （并行流多线程同时撤销、订阅无错误处理与背压控制）。
        // 改为 Flux.flatMap 受控并发聚合，任一失败不阻断其余。
        // fromIterable 不允许 null 元素（原 parallelStream 容忍），先移除。
        final List<String> validTokens = tokens.stream()
            .filter(java.util.Objects::nonNull)
            .filter(token -> !token.trim().isEmpty())
            .toList();
        return Flux.fromIterable(validTokens)
            .flatMap(token -> revokeToken(token)
                .doOnError(error -> log.warn("批量撤销中单个令牌失败: {}", error.getMessage())), 16)
            .then()
            .doOnSuccess(v -> log.debug("批量撤销JWT令牌完成"))
            .doOnError(error -> log.warn("批量撤销JWT令牌失败: {}", error.getMessage()));
    }
    
    /**
     * 清理过期的内存黑名单条目
     */
    public void cleanupExpiredBlacklistEntries() {
        long currentTime = System.currentTimeMillis();
        
        memoryBlacklist.entrySet().removeIf(entry -> {
            long expirationTime = entry.getValue();
            return currentTime > expirationTime;
        });
        
        log.debug("清理过期的内存黑名单条目，当前条目数: {}", memoryBlacklist.size());
    }
    
    /**
     * 获取黑名单统计信息
     * @return 黑名单统计信息
     */
    public Mono<Map<String, Object>> getBlacklistStats() {
        return Mono.fromCallable(() -> {
            Map<String, Object> stats = new HashMap<>();
            stats.put("memoryBlacklistSize", memoryBlacklist.size());
            stats.put("blacklistEnabled", securityProperties.getJwt().isBlacklistEnabled());
            stats.put("lastCleanupTime", System.currentTimeMillis());
            
            return stats;
        });
    }
    
    /**
     * 将令牌加入内存黑名单
     */
    private void addToMemoryBlacklist(final String token) {
        try {
            // 计算令牌过期时间（简单实现：使用配置的过期时间）
            long expirationTime = System.currentTimeMillis()
            + (securityProperties.getJwt().getExpirationMinutes() * 60 * 1000);

            String tokenHash = memoryBlacklistKey(token);
            memoryBlacklist.put(tokenHash, expirationTime);

            log.debug("令牌已加入内存黑名单: {}", tokenHash);

        } catch (Exception e) {
            log.warn("将令牌加入内存黑名单时发生错误", e);
        }
    }

    /**
     * 检查令牌是否在内存黑名单中
     */
    private boolean isInMemoryBlacklist(final String token) {
        try {
            String tokenHash = memoryBlacklistKey(token);
            Long expirationTime = memoryBlacklist.get(tokenHash);
            
            if (expirationTime == null) {
                return false;
            }
            
            // 检查是否过期
            if (System.currentTimeMillis() > expirationTime) {
                memoryBlacklist.remove(tokenHash);
                return false;
            }
            
            return true;
            
        } catch (Exception e) {
            log.warn("检查内存黑名单时发生错误", e);
            return false;
        }
    }
    
    /**
     * 内存黑名单键：SHA-256 摘要。
     *
     * <p>原实现用 {@code String.hashCode()} 作键——32 位哈希空间下恶意构造
     * 碰撞对可能让未撤销令牌被误判为已撤销（错杀），且理论上可反向利用；
     * 改用与持久化层一致的 TokenHashUtils.hashToken（SHA-256）消除碰撞面。
     */
    private String memoryBlacklistKey(final String token) {
        return TokenHashUtils.hashToken(token);
    }

    /**
     * 保存令牌元数据（在令牌颁发时调用）
     * @param token JWT令牌
     * @param userId 用户ID
     * @param deviceInfo 设备信息
     * @param ipAddress IP地址
     * @param userAgent 用户代理
     * @return 保存操作结果
     */
    public Mono<Void> saveTokenMetadata(
            final String token, final String userId,
            final String deviceInfo, final String ipAddress,
            final String userAgent) {
        // 记录审计日志
        Mono<Void> auditMono = Mono.empty();
        if (auditService != null) {
            String tokenId = TokenHashUtils.hashToken(token);
            auditMono = auditService.auditTokenIssued(userId, tokenId, ipAddress, userAgent)
                .onErrorResume(ex -> {
                    log.warn("记录令牌颁发审计失败: {}", ex.getMessage());
                    return Mono.empty();
                });
        }
        
        // 保存持久化数据
        Mono<Void> persistMono = Mono.empty();
        if (jwtPersistenceService != null) {
            persistMono = Mono.fromCallable(() -> {
                try {
                    String tokenHash = TokenHashUtils.hashToken(token);
                    
                    JwtTokenInfo tokenInfo = new JwtTokenInfo();
                    tokenInfo.setId(UUID.randomUUID().toString());
                    tokenInfo.setUserId(userId);
                    tokenInfo.setTokenHash(tokenHash);
                    tokenInfo.setToken(null); // 不存储完整令牌，只存储哈希
                    tokenInfo.setTokenType("Bearer");
                    tokenInfo.setStatus(TokenStatus.ACTIVE);
                    tokenInfo.setIssuedAt(LocalDateTime.now());
                    
                    // 从令牌中提取过期时间
                    try {
                        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(
                            securityProperties.getJwt().getExpirationMinutes());
                        tokenInfo.setExpiresAt(expiresAt);
                    } catch (Exception e) {
                        log.warn("无法从令牌中提取过期时间，使用默认值", e);
                        tokenInfo.setExpiresAt(LocalDateTime.now().plusMinutes(
                            securityProperties.getJwt().getExpirationMinutes()));
                    }
                    
                    tokenInfo.setDeviceInfo(deviceInfo);
                    tokenInfo.setIpAddress(ipAddress);
                    tokenInfo.setUserAgent(userAgent);
                    tokenInfo.setCreatedAt(LocalDateTime.now());
                    tokenInfo.setUpdatedAt(LocalDateTime.now());
                    
                    return tokenInfo;
                } catch (Exception e) {
                    log.error("创建令牌元数据时发生错误", e);
                    throw new RuntimeException("Failed to create token metadata", e);
                }
            })
            .flatMap(jwtPersistenceService::saveToken)
            .doOnSuccess(v -> log.debug("令牌元数据保存成功: userId={}", userId))
            .doOnError(error -> log.warn("令牌元数据保存失败: {}", error.getMessage()));
        }
        
        return Mono.when(auditMono, persistMono);
    }
    
    /**
     * 在令牌刷新时保存新令牌并撤销旧令牌
     */
    private Mono<Void> saveTokenOnRefresh(final String oldToken, final String newToken) {
        return jwtTokenValidator.extractUserId(oldToken)
            .flatMap(userId -> {
                // 撤销旧令牌
                String oldTokenHash = TokenHashUtils.hashToken(oldToken);
                Mono<Void> revokeOld = jwtPersistenceService.updateTokenStatus(
                    oldTokenHash, TokenStatus.REVOKED)
                    .doOnError(error -> log.warn("更新旧令牌状态失败: {}", error.getMessage()))
                    .onErrorResume(ex -> Mono.empty());
                
                // 保存新令牌元数据
                Mono<Void> saveNew = saveTokenMetadata(newToken, userId, null, null, null)
                    .doOnError(error -> log.warn("保存新令牌元数据失败: {}", error.getMessage()))
                    .onErrorResume(ex -> Mono.empty());
                
                return Mono.when(revokeOld, saveNew);
            })
            .onErrorResume(ex -> {
                log.warn("令牌刷新时的持久化操作失败: {}", ex.getMessage());
                return Mono.empty(); // 不影响主要的刷新流程
            });
    }

    /**
     * 在令牌刷新时保存新令牌并撤销旧令牌（带上下文信息）
     */
    public Mono<Void> saveTokenOnRefreshWithContext(
            final String oldToken, final String newToken,
            final String deviceInfo, final String ipAddress,
            final String userAgent) {
        return jwtTokenValidator.extractUserId(oldToken)
            .flatMap(userId -> {
                // 撤销旧令牌
                String oldTokenHash = TokenHashUtils.hashToken(oldToken);
                Mono<Void> revokeOld = jwtPersistenceService.updateTokenStatus(
                    oldTokenHash, TokenStatus.REVOKED)
                    .doOnError(error -> log.warn("更新旧令牌状态失败: {}", error.getMessage()))
                    .onErrorResume(ex -> Mono.empty());
                
                // 保存新令牌元数据（包含上下文信息）
                Mono<Void> saveNew = saveTokenMetadata(newToken, userId, deviceInfo, ipAddress, userAgent)
                    .doOnError(error -> log.warn("保存新令牌元数据失败: {}", error.getMessage()))
                    .onErrorResume(ex -> Mono.empty());
                
                return Mono.when(revokeOld, saveNew);
            })
            .onErrorResume(ex -> {
                log.warn("令牌刷新时的持久化操作失败: {}", ex.getMessage());
                return Mono.empty(); // 不影响主要的刷新流程
            });
    }
    
    /**
     * 在令牌撤销时更新持久化状态
     */
    private Mono<Void> updateTokenStatusOnRevoke(final String token, final String reason, final String revokedBy) {
        if (jwtPersistenceService == null && jwtBlacklistService == null && jwtTokenLifecycleService == null) {
            return Mono.empty();
        }
        
        String tokenHash = TokenHashUtils.hashToken(token);
        
        // 优先使用生命周期服务进行状态更新
        Mono<Void> updateStatus = Mono.empty();
        if (jwtTokenLifecycleService != null) {
            updateStatus = jwtTokenLifecycleService.updateTokenStatus(tokenHash, TokenStatus.REVOKED, reason, revokedBy)
                .onErrorResume(ex -> {
                    log.warn("使用生命周期服务更新令牌状态失败: {}", ex.getMessage());
                    return Mono.empty();
                });
        } else if (jwtPersistenceService != null) {
            // 回退到直接使用持久化服务
            updateStatus = jwtPersistenceService.findByTokenHash(tokenHash)
                .flatMap(tokenInfo -> {
                    tokenInfo.setStatus(TokenStatus.REVOKED);
                    tokenInfo.setRevokeReason(reason);
                    tokenInfo.setRevokedBy(revokedBy);
                    tokenInfo.setRevokedAt(LocalDateTime.now());
                    tokenInfo.setUpdatedAt(LocalDateTime.now());
                    return jwtPersistenceService.saveToken(tokenInfo);
                })
                .onErrorResume(ex -> {
                    log.warn("更新令牌持久化状态失败: {}", ex.getMessage());
                    return Mono.empty();
                });
        }
        
        Mono<Void> addToBlacklist = Mono.empty();
        if (jwtBlacklistService != null) {
            addToBlacklist = jwtBlacklistService.addToBlacklist(tokenHash, reason, revokedBy)
                .onErrorResume(ex -> {
                    log.warn("添加到黑名单失败: {}", ex.getMessage());
                    return Mono.empty();
                });
        }
        
        return Mono.when(updateStatus, addToBlacklist);
    }
}