/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.unreal.modelrouter.enterprise.config.TenantContextHolder;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;
import org.unreal.modelrouter.monitor.service.TokenUsageService;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;
import org.unreal.modelrouter.persistence.store.OssModelPriceStore;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * OSS 基础价 → 计量落库集成回归（V21，方案 §6.2）：
 * 真实 CommunityPriceResolver + mock Store + 真实 TokenUsageService.resolvePriceSnapshot，
 * 验证落库快照、缓存加权与 metadata 分项（账单只消费快照，故快照正确即账单正确）。
 *
 * @author Trunkline Team
 */
class OssPricingRecordingIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OssModelPriceStore store;
    private TokenUsageRepository repository;
    private TokenUsageService service;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setDelegate(null);
        store = mock(OssModelPriceStore.class);
        repository = mock(TokenUsageRepository.class);
        when(repository.save(any(TokenUsageEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        service = new TokenUsageService(repository, new CommunityPriceResolver(store),
                mock(org.unreal.modelrouter.enterprise.spi.BillingProvider.class));
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.setDelegate(null);
    }

    private static TokenUsageRecordDTO record(final long prompt, final long completion, final long cached) {
        return TokenUsageRecordDTO.builder()
                .traceId("trace-v21")
                .serviceType("chat")
                .modelName("gpt-4o")
                .instanceName("gpt-4o-instance")
                .promptTokens(prompt)
                .completionTokens(completion)
                .totalTokens(prompt + completion)
                .cacheHitTokens(cached)
                .isSuccess(true)
                .occurredAt(LocalDateTime.now())
                .build();
    }

    private TokenUsageEntity capture() {
        final ArgumentCaptor<TokenUsageEntity> captor = ArgumentCaptor.forClass(TokenUsageEntity.class);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("有价落库：priceMissing=false、version=oss-flat、快照为表内三价")
    void pricedSnapshot() {
        when(store.find("gpt-4o-instance")).thenReturn(Optional.of(new OssModelPriceStore.PriceRow(
                "gpt-4o-instance", "chat", new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), "CNY", true, null)));

        service.doRecordTokenUsage(record(1000L, 500L, 0L));

        final TokenUsageEntity entity = capture();
        assertFalse(entity.getPriceMissing());
        assertEquals(0, new BigDecimal("0.1").compareTo(entity.getPriceInputSnapshot()));
        assertEquals(0, new BigDecimal("0.2").compareTo(entity.getPriceOutputSnapshot()));
        assertEquals("oss-flat", entity.getPriceVersion());
    }

    @Test
    @DisplayName("删价后落库：priceMissing=true、三快照列全 null（回到未定价）")
    void unpricedAfterDelete() {
        when(store.find("gpt-4o-instance")).thenReturn(Optional.empty());
        service.doRecordTokenUsage(record(1000L, 500L, 0L));
        final TokenUsageEntity entity = capture();
        assertEquals(Boolean.TRUE, entity.getPriceMissing());
        assertEquals(null, entity.getPriceInputSnapshot());
        assertEquals(null, entity.getPriceOutputSnapshot());
        assertEquals(null, entity.getPriceVersion());
    }

    @Test
    @DisplayName("缓存结算回归：落库快照=effective 价、version 带 #C 指纹、metadata 六项分项齐全")
    void cachedSnapshotAndMetadata() throws Exception {
        when(store.find("gpt-4o-instance")).thenReturn(Optional.of(new OssModelPriceStore.PriceRow(
                "gpt-4o-instance", "chat", new BigDecimal("0.1"), new BigDecimal("0.2"),
                new BigDecimal("0.05"), "CNY", true, null)));

        service.doRecordTokenUsage(record(1000L, 500L, 200L));

        final TokenUsageEntity entity = capture();
        assertFalse(entity.getPriceMissing());
        assertEquals(0, new BigDecimal("0.090000").compareTo(entity.getPriceInputSnapshot()));
        assertEquals("oss-flat#C200@0.05", entity.getPriceVersion());

        assertNotNull(entity.getMetadata());
        final JsonNode detail = MAPPER.readTree(entity.getMetadata()).get("pricingDetail");
        assertNotNull(detail);
        assertEquals("FLAT", detail.get("mode").asText());
        assertEquals("0.090000", detail.get("effectiveInput").asText());
        assertEquals("0.190000", detail.get("exactCost").asText());
        assertEquals("0.05", detail.get("cacheHitUnitPrice").asText());
        assertEquals("0.1", detail.get("cacheMissUnitPrice").asText());
        assertEquals(200L, detail.get("cacheTokens").asLong());
        assertTrue(detail.has("pricingKey"));
    }
}
