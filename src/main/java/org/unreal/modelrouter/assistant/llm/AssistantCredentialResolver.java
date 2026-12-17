/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.llm;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.auth.security.service.ApiKeyPlaintextCipher;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;

/**
 * AI 助手内部凭证解析器——按系统 keyId 取回明文，供 loopback 调用自家网关。
 *
 * <p><b>安全边界</b>：</p>
 * <ol>
 *   <li>只认 {@code metadata.system=true} 的服务端系统 key——普通用户 key / 伪造 keyId 一律拒绝；</li>
 *   <li>经 {@code keyId→keyIdIndex→keyHash→apiKeyCache} 取<b>权威对象</b>（含 {@code keyEncrypted}），
 *       不从 {@code createSecureCopy()} 取（它已清空密文），也不走带归属校验的
 *       {@code revealMineApiKeyValue()}；</li>
 *   <li>无对外 HTTP 入口，仅 assistant 内部调用；明文只在调用瞬间产生、不缓存、不写日志。</li>
 * </ol>
 *
 * <p>密文持久化在共享存储、重启不丢；主密钥运维注入优先，否则取持久化 pepper
 * （{@link ApiKeyPlaintextCipher}）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantCredentialResolver {

    private final ApiKeyService apiKeyService;
    private final ApiKeyPlaintextCipher plaintextCipher;

    public AssistantCredentialResolver(final ApiKeyService apiKeyService,
                                       final ApiKeyPlaintextCipher plaintextCipher) {
        this.apiKeyService = apiKeyService;
        this.plaintextCipher = plaintextCipher;
    }

    /**
     * 解析系统 key 明文。
     *
     * @param keyId 助手配置中登记的系统 keyId
     * @return 明文 key（Bearer 用）
     * @throws CredentialUnavailable keyId 无效 / 非系统 key / 密文缺失时抛出
     */
    public String resolve(final String keyId) throws CredentialUnavailable {
        if (keyId == null || keyId.isBlank()) {
            throw new CredentialUnavailable("系统 keyId 未配置");
        }
        final String keyHash = apiKeyService.getKeyIdIndex().get(keyId);
        if (keyHash == null) {
            throw new CredentialUnavailable("系统 key 不存在: " + keyId);
        }
        final ApiKey ak = apiKeyService.getApiKeyCache().get(keyHash);
        if (ak == null) {
            throw new CredentialUnavailable("系统 key 缓存未加载: " + keyId);
        }
        // 只认服务端盖章的系统 key；普通 key / 伪造 keyId 在此被拒。
        if (!apiKeyService.isSystemKey(keyId)) {
            throw new CredentialUnavailable("非系统 key，拒绝解密: " + keyId);
        }
        final String encrypted = ak.getKeyEncrypted();
        if (encrypted == null || encrypted.isBlank()) {
            throw new CredentialUnavailable("系统 key 无可解密明文（存量未加密），请重新启用助手");
        }
        try {
            return plaintextCipher.decrypt(encrypted);
        } catch (final RuntimeException e) {
            throw new CredentialUnavailable("系统 key 解密失败（主密钥可能已更换）");
        }
    }

    /** 凭证不可用信号——由 AssistantLlmClient 转 LlmUnavailable 降级。 */
    public static final class CredentialUnavailable extends Exception {
        public CredentialUnavailable(final String message) {
            super(message);
        }
    }
}
