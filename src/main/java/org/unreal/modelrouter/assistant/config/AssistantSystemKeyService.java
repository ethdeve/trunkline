/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.dto.ApiKeyCreateRequest;
import org.unreal.modelrouter.auth.security.dto.ApiKeyCreationVO;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * AI 助手系统 key 供给器——启用时幂等创建专用系统 key。
 *
 * <p><b>确定性 keyId</b>：固定为 {@link #SYSTEM_KEY_ID}（可带租户后缀），关闭重开
 * 复用同一 key，不新建、成本连续（方案 §5.6 J2）。keyId 不是密钥明文、不敏感，
 * 不需要存配置键——各组件统一用本常量，避免配置漂移。</p>
 *
 * <p><b>关闭语义</b>：助手总闸 enabled=false 只停用业务端点，不删系统 key；
 * 重开时 ensure() 检出 key 仍在（isSystemKey=true）直接复用。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantSystemKeyService {

    /** 系统 key 固定 ID（单租户私有化场景）。明文不可见、UI 不枚举。 */
    public static final String SYSTEM_KEY_ID = "system-assistant-default";

    private final ApiKeyService apiKeyService;
    private final String tenantId;

    public AssistantSystemKeyService(final ApiKeyService apiKeyService,
                                     @Value("${trunkline.assistant.system-key-tenant:default}") final String tenantId) {
        this.apiKeyService = apiKeyService;
        this.tenantId = tenantId;
    }

    /**
     * 确保系统 key 存在且为系统 key（幂等）。
     *
     * <p>阻塞 JDBC 落在 boundedElastic。已存在（含其它副本创建、经广播已同步）则直接复用；
     * 首次创建走 {@code createApiKeyInternal(systemInternal=true)}，服务端写
     * {@code metadata.system=true}，并复用既有持久化/广播链路。</p>
     *
     * @return 系统 keyId（恒 {@link #SYSTEM_KEY_ID}）
     */
    public Mono<String> ensureSystemKey() {
        return Mono.fromCallable(() -> {
            if (apiKeyService.isSystemKey(SYSTEM_KEY_ID)) {
                log.debug("AI 助手系统 key 已存在，复用: {}", SYSTEM_KEY_ID);
                return SYSTEM_KEY_ID;
            }
            final ApiKeyCreateRequest req = ApiKeyCreateRequest.builder()
                    .keyId(SYSTEM_KEY_ID)
                    .description("AI 助手内部专用系统 key（UI 不可见，成本独立核算）")
                    .enabled(true)
                    .build();
            // systemInternal=true 仅服务端可见；明文不回前端（holder≠by，自建场景除外）。
            final ApiKeyCreationVO created = apiKeyService
                    .createApiKeyInternal(req, "assistant", null, tenantId, true).block();
            log.info("AI 助手系统 key 已创建: {}", created == null ? SYSTEM_KEY_ID : created.getKeyId());
            return SYSTEM_KEY_ID;
        }).subscribeOn(Schedulers.boundedElastic())
          .onErrorResume(e -> {
              log.warn("AI 助手系统 key 创建/复用失败，助手将降级: {}", e.toString());
              return Mono.just(SYSTEM_KEY_ID);
          });
    }
}
