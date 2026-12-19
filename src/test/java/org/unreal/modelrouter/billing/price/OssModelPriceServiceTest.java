/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceCatalogItemDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceUpsertRequest;
import org.unreal.modelrouter.persistence.jpa.entity.ModelProviderEntity;
import org.unreal.modelrouter.persistence.jpa.entity.ServiceConfigEntity;
import org.unreal.modelrouter.persistence.jpa.entity.ServiceInstanceEntity;
import org.unreal.modelrouter.persistence.jpa.repository.InstanceCircuitBreakerRepository;
import org.unreal.modelrouter.persistence.jpa.repository.InstanceRateLimitRepository;
import org.unreal.modelrouter.persistence.jpa.repository.ModelProviderRepository;
import org.unreal.modelrouter.persistence.jpa.repository.ServiceConfigRepository;
import org.unreal.modelrouter.persistence.jpa.repository.ServiceInstanceRepository;
import org.unreal.modelrouter.persistence.store.OssModelPriceStore;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OSS 价表服务层测试（V21）：catalog 合并、三价落列、pricingState、未配置显 0。
 *
 * @author Trunkline Team
 */
class OssModelPriceServiceTest {

    private OssModelPriceStore store;
    private ServiceInstanceRepository instanceRepository;
    private ModelProviderRepository providerRepository;
    private ServiceConfigRepository serviceConfigRepository;
    private InstanceCircuitBreakerRepository circuitBreakerRepository;
    private InstanceRateLimitRepository rateLimitRepository;
    private OssModelPriceService service;

    @BeforeEach
    void setUp() {
        store = mock(OssModelPriceStore.class);
        instanceRepository = mock(ServiceInstanceRepository.class);
        providerRepository = mock(ModelProviderRepository.class);
        serviceConfigRepository = mock(ServiceConfigRepository.class);
        circuitBreakerRepository = mock(InstanceCircuitBreakerRepository.class);
        rateLimitRepository = mock(InstanceRateLimitRepository.class);
        service = new OssModelPriceService(store, instanceRepository, providerRepository,
                serviceConfigRepository, circuitBreakerRepository, rateLimitRepository);
    }

    @Test
    @DisplayName("upsert：三价原样下发 Store，返回 PRICED DTO、priceCache 缺则 0")
    void upsertPassesThreePrices() {
        final OssModelPriceStore.PriceRow row = new OssModelPriceStore.PriceRow("m1", "chat",
                new BigDecimal("0.1"), new BigDecimal("0.2"), null, "CNY", true, null);
        when(store.upsert(any(OssModelPriceStore.Upsert.class))).thenReturn(row);
        final OssModelPriceDTO dto = service.upsert("m1", OssModelPriceUpsertRequest.builder()
                .priceInput(new BigDecimal("0.1")).priceOutput(new BigDecimal("0.2")).build(), "admin");
        assertEquals("m1", dto.getModelName());
        assertEquals("PRICED", dto.getPricingState());
        assertEquals(BigDecimal.ZERO, dto.getPriceCache());
        verify(store).upsert(any(OssModelPriceStore.Upsert.class));
    }

    @Test
    @DisplayName("listAll：半价行判 UNPRICED，双 0 行判 UNPRICED（D2 无 FREE）")
    void listAllPricingState() {
        when(store.findAll()).thenReturn(List.of(
                new OssModelPriceStore.PriceRow("half", null, BigDecimal.ONE, null, null, "CNY", true, null),
                new OssModelPriceStore.PriceRow("zero", null, BigDecimal.ZERO, BigDecimal.ZERO,
                        null, "CNY", true, null)));
        final List<OssModelPriceDTO> rows = service.listAll();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> "UNPRICED".equals(r.getPricingState())));
    }

    @Test
    @DisplayName("catalog：未配置价的实例仍返回条目，三价显式 0、hasPrice=false、pricingState=UNPRICED")
    void catalogMergesInstances() {
        when(store.findAll()).thenReturn(List.of());
        final ModelProviderEntity provider = new ModelProviderEntity();
        provider.setId(1L);
        provider.setName("openai");
        when(providerRepository.findAll()).thenReturn(List.of(provider));

        final ServiceConfigEntity cfg = new ServiceConfigEntity();
        cfg.setId(10L);
        cfg.setServiceType("chat");
        when(serviceConfigRepository.findAll()).thenReturn(List.of(cfg));

        final ServiceInstanceEntity instance = new ServiceInstanceEntity();
        instance.setId(100L);
        instance.setInstanceName("gpt-4o");
        instance.setProviderId(1L);
        instance.setServiceConfigId(10L);
        when(instanceRepository.findAll()).thenReturn(List.of(instance));
        when(circuitBreakerRepository.findByInstanceId(100L)).thenReturn(Optional.empty());
        when(rateLimitRepository.findByInstanceId(100L)).thenReturn(Optional.empty());

        final List<OssModelPriceCatalogItemDTO> items = service.catalog();
        assertEquals(1, items.size());
        final OssModelPriceCatalogItemDTO item = items.get(0);
        assertEquals("gpt-4o", item.getModelName());
        assertEquals("PROVIDER_MODEL", item.getKind());
        assertEquals("openai", item.getProviderName());
        assertEquals("chat", item.getServiceType());
        assertEquals(100L, item.getInstanceId());
        assertFalse(item.getHasPrice());
        assertEquals(BigDecimal.ZERO, item.getPriceInput());
        assertEquals(BigDecimal.ZERO, item.getPriceOutput());
        assertEquals(BigDecimal.ZERO, item.getPriceCache());
        assertEquals("CNY", item.getCurrency());
        assertEquals("UNPRICED", item.getPricingState());
        assertFalse(item.getCircuitBreakerEnabled());
        assertFalse(item.getRateLimitEnabled());
    }

    @Test
    @DisplayName("delete：委托 Store 删除")
    void deleteDelegates() {
        service.delete("m1", "admin");
        verify(store).delete("m1");
    }
}
