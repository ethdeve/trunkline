/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.llm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.auth.security.config.properties.ApiKey;
import org.unreal.modelrouter.auth.security.service.ApiKeyPlaintextCipher;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内部凭证解析器单测：仅服务端 system key 可取明文，普通 key / 伪造 keyId 拒绝。
 */
class AssistantCredentialResolverTest {

    private static final String KID = "system-assistant-default";
    private static final String KH = "hash-1";

    private ApiKeyService apiKeyService;
    private ApiKeyPlaintextCipher cipher;
    private AssistantCredentialResolver resolver;

    @BeforeEach
    void setUp() {
        apiKeyService = mock(ApiKeyService.class);
        cipher = mock(ApiKeyPlaintextCipher.class);
        resolver = new AssistantCredentialResolver(apiKeyService, cipher);

        when(apiKeyService.getKeyIdIndex()).thenReturn(Map.of(KID, KH));
        final ApiKey ak = ApiKey.builder().keyId(KID).keyEncrypted("ciphertext").build();
        when(apiKeyService.getApiKeyCache()).thenReturn(Map.of(KH, ak));
    }

    @Test
    @DisplayName("系统 key：校验通过后从权威对象密文解密")
    void resolvesSystemKey() throws Exception {
        when(apiKeyService.isSystemKey(KID)).thenReturn(true);
        when(cipher.decrypt("ciphertext")).thenReturn("sk-plaintext");

        assertEquals("sk-plaintext", resolver.resolve(KID));
        verify(cipher).decrypt("ciphertext");
    }

    @Test
    @DisplayName("普通 key（非 system）拒绝，且绝不解密")
    void rejectsNonSystemKey() {
        when(apiKeyService.isSystemKey(KID)).thenReturn(false);

        assertThrows(AssistantCredentialResolver.CredentialUnavailable.class, () -> resolver.resolve(KID));
        verify(cipher, never()).decrypt("ciphertext");
    }

    @Test
    @DisplayName("不存在的 keyId 拒绝")
    void rejectsUnknownKeyId() {
        assertThrows(AssistantCredentialResolver.CredentialUnavailable.class, () -> resolver.resolve("fake-id"));
    }

    @Test
    @DisplayName("空 keyId 拒绝")
    void rejectsBlankKeyId() {
        assertThrows(AssistantCredentialResolver.CredentialUnavailable.class, () -> resolver.resolve("  "));
    }

    @Test
    @DisplayName("无密文的存量 key 拒绝解密")
    void rejectsMissingCiphertext() {
        when(apiKeyService.isSystemKey(KID)).thenReturn(true);
        final ApiKey noCipher = ApiKey.builder().keyId(KID).keyEncrypted(null).metadata(new HashMap<>()).build();
        when(apiKeyService.getApiKeyCache()).thenReturn(Map.of(KH, noCipher));

        assertThrows(AssistantCredentialResolver.CredentialUnavailable.class, () -> resolver.resolve(KID));
        verify(cipher, never()).decrypt(org.mockito.ArgumentMatchers.anyString());
    }
}
