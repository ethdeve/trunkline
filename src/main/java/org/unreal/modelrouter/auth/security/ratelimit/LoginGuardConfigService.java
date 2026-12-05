/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.ratelimit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.persistence.jpa.entity.LoginGuardConfigEntity;
import org.unreal.modelrouter.persistence.jpa.repository.LoginGuardConfigRepository;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 登录保护配置的持久化与生效（P14，上游 3.9.1 issue #1176 移植）。
 *
 * <p>加载口径与 {@code jwt_accounts} 一致：YAML 只提供「首次初始值」，一旦落库就以数据库为准。
 * 启动完成时 {@link #seedIfEmpty()} 检查表里有没有那一行 —— 没有就把 {@code @Value} 读到的
 * 默认值写进去；有就把库里的值推给 {@link LoginBruteForceGuard}。之后每次修改都「写库 + 立即热改」，
 * 不需要重启，也不存在「配置文件覆盖数据库」的歧义。</p>
 *
 * <p>读库失败一律 fail-soft：启动期不打断服务、保持 YAML 默认值；下一次请求懒加载重试。
 * 阈值本身由 {@link LoginGuardSettings} 紧凑构造器校验，非法值统一 400。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginGuardConfigService {

    private final LoginGuardConfigRepository repository;
    private final LoginBruteForceGuard guard;
    private final ExtendedSecurityAuditService auditService;

    /** 只加载一次：避免每次请求都读库。 */
    private final AtomicBoolean loaded = new AtomicBoolean(false);

    /**
     * 启动完成后把「库里的值」或「YAML 默认值」落到 guard。
     * 监听 {@link ApplicationReadyEvent} 而非 {@code @PostConstruct}：要读库，而库可能由
     * Flyway / JPA 在更晚阶段才就绪。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void seedIfEmpty() {
        try {
            final LoginGuardSettings current = guard.settings();
            final LoginGuardConfigEntity existing = repository.findAll().stream().findFirst().orElse(null);
            if (existing == null) {
                final LoginGuardConfigEntity seeded = LoginGuardConfigEntity.builder()
                        .configId(LoginGuardConfigEntity.DEFAULT_ID)
                        .maxFailuresPerPrincipal(current.maxFailuresPerPrincipal())
                        .maxFailuresPerIp(current.maxFailuresPerIp())
                        .windowMinutes(current.windowMinutes())
                        .lockMinutes(current.lockMinutes())
                        .updatedBy("system")
                        .updatedAt(LocalDateTime.now())
                        .build();
                repository.save(seeded);
                log.info("登录保护配置首次落库（来源 YAML 默认值）: principal={}, ip={}, window={}min, lock={}min",
                        current.maxFailuresPerPrincipal(), current.maxFailuresPerIp(),
                        current.windowMinutes(), current.lockMinutes());
            } else {
                guard.applySettings(fromEntity(existing));
                log.info("登录保护配置从数据库加载: principal={}, ip={}, window={}min, lock={}min（更新于 {} by {}）",
                        existing.getMaxFailuresPerPrincipal(), existing.getMaxFailuresPerIp(),
                        existing.getWindowMinutes(), existing.getLockMinutes(),
                        existing.getUpdatedAt(), existing.getUpdatedBy());
            }
            loaded.set(true);
        } catch (RuntimeException ex) {
            // 启动期读库失败不得打断服务：保持 YAML 默认值继续跑
            log.warn("登录保护配置加载失败，保持 YAML 默认值: {}", ex.getMessage());
            loaded.set(false);
        }
    }

    /** 当前生效配置（含来源信息）。 */
    @Transactional(readOnly = true)
    public ConfigView current() {
        ensureLoaded();
        final LoginGuardSettings settings = guard.settings();
        final LoginGuardConfigEntity entity = repository.findAll().stream().findFirst().orElse(null);
        return new ConfigView(settings.maxFailuresPerPrincipal(), settings.maxFailuresPerIp(),
                settings.windowMinutes(), settings.lockMinutes(),
                entity == null ? null : entity.getUpdatedAt(),
                entity == null ? null : entity.getUpdatedBy());
    }

    /** 修改配置：写库 → 立即热改 → 写审计。 */
    @Transactional
    public ConfigView update(final LoginGuardSettings settings, final String operator) {
        final LoginGuardSettings before = guard.settings();
        final LoginGuardConfigEntity entity = repository.findAll().stream().findFirst()
                .orElseGet(() -> LoginGuardConfigEntity.builder()
                        .configId(LoginGuardConfigEntity.DEFAULT_ID)
                        .build());
        entity.setMaxFailuresPerPrincipal(settings.maxFailuresPerPrincipal());
        entity.setMaxFailuresPerIp(settings.maxFailuresPerIp());
        entity.setWindowMinutes(settings.windowMinutes());
        entity.setLockMinutes(settings.lockMinutes());
        entity.setUpdatedBy(operator);
        entity.setUpdatedAt(LocalDateTime.now());
        repository.save(entity);
        guard.applySettings(settings);
        audit(AuditEventType.LOGIN_GUARD_CONFIG_CHANGED,
                "登录保护配置变更: before=" + describe(before) + ", after=" + describe(settings)
                        + ", operator=" + operator,
                operator);
        log.info("登录保护配置已更新 by {}: before={}, after={}", operator, describe(before), describe(settings));
        return new ConfigView(settings.maxFailuresPerPrincipal(), settings.maxFailuresPerIp(),
                settings.windowMinutes(), settings.lockMinutes(), entity.getUpdatedAt(), entity.getUpdatedBy());
    }

    /** 当前被锁定的主体（只含仍在锁定窗口内的）。 */
    public List<LoginBruteForceGuard.LockedPrincipal> lockedPrincipals() {
        return guard.snapshotLocked();
    }

    /** 手动解除锁定。 */
    public int unlock(final String username, final String ip, final String operator) {
        final int cleared = guard.unlock(username, ip);
        audit(AuditEventType.LOGIN_GUARD_UNLOCKED,
                "手动解除登录锁定: username=" + nullSafe(username) + ", ip=" + nullSafe(ip)
                        + ", cleared=" + cleared + ", operator=" + operator,
                operator);
        log.info("手动解除登录锁定 by {}: username={}, ip={}, cleared={}", operator, username, ip, cleared);
        return cleared;
    }

    /**
     * 校验并构造参数；非法值转成 400。本仓无 {@code ClientErrors} 体系，
     * 校验语是阈值取值要求（对调用方可见），直接以 INVALID_REQUEST 字符串码外显。
     */
    public static LoginGuardSettings validated(final Integer maxFailuresPerPrincipal, final Integer maxFailuresPerIp,
            final Integer windowMinutes, final Integer lockMinutes) {
        if (maxFailuresPerPrincipal == null || maxFailuresPerIp == null
                || windowMinutes == null || lockMinutes == null) {
            throw ApiException.of("INVALID_REQUEST", "四个阈值都必须提供", HttpStatus.BAD_REQUEST);
        }
        try {
            return new LoginGuardSettings(maxFailuresPerPrincipal, maxFailuresPerIp, windowMinutes, lockMinutes);
        } catch (IllegalArgumentException ex) {
            throw ApiException.of("INVALID_REQUEST", ex.getMessage(), HttpStatus.BAD_REQUEST);
        }
    }

    private void ensureLoaded() {
        if (loaded.compareAndSet(false, true)) {
            try {
                repository.findAll().stream().findFirst()
                        .ifPresent(entity -> guard.applySettings(fromEntity(entity)));
            } catch (RuntimeException ex) {
                loaded.set(false);
                log.warn("登录保护配置懒加载失败: {}", ex.getMessage());
            }
        }
    }

    private static LoginGuardSettings fromEntity(final LoginGuardConfigEntity entity) {
        return new LoginGuardSettings(entity.getMaxFailuresPerPrincipal(), entity.getMaxFailuresPerIp(),
                entity.getWindowMinutes(), entity.getLockMinutes());
    }

    private static String describe(final LoginGuardSettings settings) {
        return "principal=" + settings.maxFailuresPerPrincipal()
                + ",ip=" + settings.maxFailuresPerIp()
                + ",window=" + settings.windowMinutes()
                + "min,lock=" + settings.lockMinutes() + "min";
    }

    private static String nullSafe(final String value) {
        return value == null ? "" : value.trim();
    }

    private void audit(final AuditEventType eventType, final String details, final String operator) {
        if (auditService == null) {
            return;
        }
        try {
            auditService.auditSecurityEvent(eventType.name(), details, operator, null)
                    .onErrorResume(ex -> {
                        log.warn("记录 {} 审计失败: {}", eventType, ex.getMessage());
                        return Mono.empty();
                    })
                    .subscribe();
        } catch (RuntimeException ex) {
            log.warn("记录 {} 审计失败: {}", eventType, ex.getMessage());
        }
    }

    /**
     * 配置快照视图（含最后修改人与时间）。
     */
    public record ConfigView(int maxFailuresPerPrincipal, int maxFailuresPerIp, int windowMinutes, int lockMinutes,
            LocalDateTime updatedAt, String updatedBy) {
    }
}
