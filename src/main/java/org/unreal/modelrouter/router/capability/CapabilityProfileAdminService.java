/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.jpa.entity.ModelCapabilityProfileEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ModelCapabilityProfileRepository;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 画像库管理：CRUD + 种子补种 + 审计 + 广播（T3a，v2.1 方案）。
 *
 * <p>DB 是唯一事实源；写后清本副本快照并在<b>事务提交后</b>发布失效信号。
 * 审计复用 SYSTEM_MAINTENANCE + 响应式异步写入（SecurityAuditEvent 在 auth.security.model 包）。</p>
 *
 * @author Trunkline Team
 */
@Service
public class CapabilityProfileAdminService implements ApplicationRunner {

    private static final Logger logger = LoggerFactory.getLogger(CapabilityProfileAdminService.class);
    private static final TypeReference<List<String>> LIST_STRINGS = new TypeReference<>() { };
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final ModelCapabilityProfileRepository repository;
    private final ObjectMapper objectMapper;
    private final CompositeProfileProvider compositeProvider;
    private final SecurityAuditService auditService;

    public CapabilityProfileAdminService(final ModelCapabilityProfileRepository repository,
                                         final ObjectMapper objectMapper,
                                         final CompositeProfileProvider compositeProvider,
                                         final SecurityAuditService auditService) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.compositeProvider = compositeProvider;
        this.auditService = auditService;
    }

    @Override
    public void run(final ApplicationArguments args) {
        final int added = syncBuiltin();
        logger.info("画像种子启动补种完成：新增 {} 条", added);
    }

    /** 管理端：全部画像（含软删行）转 AdminView。 */
    public List<ProfileAdminView> listAllForAdmin() {
        final List<ProfileAdminView> list = new ArrayList<>();
        for (ModelCapabilityProfileEntity e : repository.findAllByOrderByCanonicalIdAsc()) {
            list.add(toView(e));
        }
        return list;
    }

    /** 新增或整条更新（version 乐观锁；包含软删行时可复活）。source 服务端裁决为 persisted。 */
    @Transactional
    public ProfileAdminView save(final ProfileUpsertRequest request, final String operator) {
        return saveWithSource(request, operator, ModelCapabilityProfile.SOURCE_PERSISTED);
    }

    /**
     * A2 画像生成确认入库：走与 PUT 完全相同的白名单校验/乐观锁/审计/广播链路，
     * 仅 source 由服务端裁决为入参（persisted=人工 / ai=AI 生成），客户端不可绕过。
     */
    @Transactional
    public ProfileAdminView saveWithSource(final ProfileUpsertRequest request, final String operator,
                                           final String source) {
        ProfileValidator.validate(request);
        final String id = requireText(request.getCanonicalId(), "canonicalId");
        final Optional<ModelCapabilityProfileEntity> existing = repository.findByCanonicalId(id);
        final ModelCapabilityProfileEntity entity = existing.orElseGet(ModelCapabilityProfileEntity::new);
        if (existing.isPresent() && request.getVersion() != null
                && !request.getVersion().equals(existing.get().getVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "画像版本冲突，请刷新后重试: " + id);
        }
        entity.setCanonicalId(id);
        entity.setModelId(request.getModelId());
        entity.setVendor(request.getVendor());
        entity.setServiceType(request.getServiceType());
        entity.setAliases(writeList(request.getAliases()));
        entity.setStrengths(writeJson(request.getStrengths()));
        entity.setUseCases(writeList(request.getUseCases()));
        entity.setFunctionCall(request.getFunctionCall());
        entity.setContextWindow(request.getContextWindow());
        entity.setMultimodal(request.getMultimodal());
        entity.setStreaming(request.getStreaming() == null || request.getStreaming());
        entity.setCost(request.getCost());
        entity.setLatency(request.getLatency());
        entity.setDescription(request.getDescription());
        entity.setSource(source == null ? ModelCapabilityProfile.SOURCE_PERSISTED : source); // 服务端裁决
        entity.setReason(request.getReason());
        entity.setVersion(existing.map(e -> e.getVersion() == null ? 0L : e.getVersion() + 1).orElse(0L));
        entity.setEnabled(true); // 软删行经 PUT 复活
        entity.setUpdatedAt(LocalDateTime.now());
        final ModelCapabilityProfileEntity saved = repository.saveAndFlush(entity);
        afterCommitRefresh("CAPABILITY_PROFILE_SAVE", id, operator);
        return toView(saved);
    }

    /** 软删除（enabled=false，不物理删；版本 +1）。 */
    @Transactional
    public void delete(final String canonicalId, final String reason, final String operator) {
        requireText(reason, "reason");
        final ModelCapabilityProfileEntity entity = repository.findByCanonicalId(canonicalId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "画像不存在: " + canonicalId));
        entity.setEnabled(false);
        entity.setReason(reason);
        entity.setVersion(entity.getVersion() == null ? 1L : entity.getVersion() + 1);
        entity.setUpdatedAt(LocalDateTime.now());
        repository.saveAndFlush(entity);
        afterCommitRefresh("CAPABILITY_PROFILE_DELETE", canonicalId, operator);
    }

    /** 幂等补种：只 insert 缺失 canonical_id（含软删行不覆盖）。 */
    @Transactional
    public int syncBuiltin() {
        int added = 0;
        for (ModelCapabilityProfile p : compositeProvider.builtinProfiles()) {
            if (repository.findByCanonicalId(p.getCanonicalId()).isPresent()) {
                continue;
            }
            final ModelCapabilityProfileEntity e = new ModelCapabilityProfileEntity();
            e.setCanonicalId(p.getCanonicalId());
            e.setModelId(p.getModelId());
            e.setVendor(p.getVendor());
            e.setServiceType(p.getServiceType());
            e.setAliases(writeList(p.getAliases()));
            e.setStrengths(writeJson(p.getStrengths()));
            e.setUseCases(writeList(p.getUseCases()));
            e.setFunctionCall(p.getFunctionCall());
            e.setContextWindow(p.getContextWindow());
            e.setMultimodal(p.getMultimodal());
            e.setStreaming(p.isStreaming());
            e.setCost(p.getCost());
            e.setLatency(p.getLatency());
            e.setDescription(p.getDescription());
            e.setSource(ModelCapabilityProfile.SOURCE_BUILTIN);
            e.setReason("内置基线种子补种");
            e.setVersion(0L);
            e.setEnabled(true);
            e.setUpdatedAt(LocalDateTime.now());
            repository.save(e);
            added++;
        }
        if (added > 0) {
            afterCommitRefresh("CAPABILITY_PROFILE_SYNC", "builtin", "system");
        }
        return added;
    }

    /** 手动刷新：清本副本快照后重读 DB。 */
    public Map<String, Object> refresh() {
        compositeProvider.clearDbSnapshot();
        final int count = compositeProvider.load().size();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", count);
        result.put("at", LocalDateTime.now().format(FORMATTER));
        audit("CAPABILITY_PROFILE_REFRESH", "refresh", "system");
        return result;
    }

    private ProfileAdminView toView(final ModelCapabilityProfileEntity e) {
        final ProfileAdminView v = new ProfileAdminView();
        v.setCanonicalId(e.getCanonicalId());
        v.setModelId(e.getModelId());
        v.setVendor(e.getVendor());
        v.setServiceType(e.getServiceType());
        v.setAliases(readList(e.getAliases()));
        v.setStrengths(readStrengths(e.getStrengths()));
        v.setUseCases(readList(e.getUseCases()));
        v.setFunctionCall(e.getFunctionCall());
        v.setContextWindow(e.getContextWindow());
        v.setMultimodal(e.getMultimodal());
        v.setStreaming(e.getStreaming());
        v.setCost(e.getCost());
        v.setLatency(e.getLatency());
        v.setDescription(e.getDescription());
        v.setSource(e.getSource());
        v.setReason(e.getReason());
        v.setVersion(e.getVersion());
        v.setEnabled(e.getEnabled());
        v.setUpdatedAt(e.getUpdatedAt());
        return v;
    }

    private List<String> readList(final String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json, LIST_STRINGS);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private ModelCapabilityProfile.Strengths readStrengths(final String json) {
        final ModelCapabilityProfile.Strengths s = new ModelCapabilityProfile.Strengths();
        if (json == null || json.isBlank()) {
            return s;
        }
        try {
            final var node = objectMapper.readTree(json);
            s.setCode(node.path("code").asText(ModelCapabilityProfile.UNKNOWN));
            s.setChinese(node.path("chinese").asText(ModelCapabilityProfile.UNKNOWN));
            s.setMath(node.path("math").asText(ModelCapabilityProfile.UNKNOWN));
            s.setReasoning(node.path("reasoning").asText(ModelCapabilityProfile.UNKNOWN));
        } catch (Exception ignored) {
            // unknown 保持默认
        }
        return s;
    }

    private String writeList(final List<String> list) {
        try {
            return objectMapper.writeValueAsString(list == null ? List.of() : list);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    private String writeJson(final Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? new ModelCapabilityProfile.Strengths() : value);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static String requireText(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " 不能为空");
        }
        return value.trim();
    }

    /** 事务提交后清本副本快照 + 广播其它副本失效（v2.1：publish 必须在提交后）。 */
    private void afterCommitRefresh(final String action, final String id, final String operator) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    compositeProvider.clearDbSnapshot();
                    compositeProvider.publishChanged();
                    audit(action, id, operator);
                }
            });
        } else {
            compositeProvider.clearDbSnapshot();
            compositeProvider.publishChanged();
            audit(action, id, operator);
        }
    }

    private void audit(final String action, final String id, final String operator) {
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", UUID.randomUUID().toString());
        data.put("operator", operator == null ? "system" : operator);
        data.put("at", LocalDateTime.now().format(FORMATTER));
        final SecurityAuditEvent event = SecurityAuditEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(AuditEventType.SYSTEM_MAINTENANCE.name())
                .action(action)
                .details("画像管理变更: " + id)
                .success(true)
                .timestamp(LocalDateTime.now())
                .additionalData(data)
                .build();
        auditService.recordEvent(event)
                .onErrorResume(e -> {
                    logger.warn("画像审计留痕失败（不影响主流程）: {}", e.getMessage());
                    return Mono.empty();
                })
                .subscribe();
    }
}
