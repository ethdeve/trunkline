/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceCatalogItemDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceDTO;
import org.unreal.modelrouter.billing.price.dto.OssModelPriceUpsertRequest;
import org.unreal.modelrouter.common.exception.ApiException;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OSS 基础价表服务层（V21，R18）：catalog 合并实例注册表、listAll/upsert/delete。
 *
 * <p>¥/千 token 是唯一权威口径——Service 只收/存/返 ¥/K，¥/M↔¥/K 换算边界唯一在前端
 * {@code providerPrice.ts}，本层不重复换算。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public class OssModelPriceService {

    /** OSS v1 定价状态：不引入 FREE（D2）。 */
    public static final String STATE_UNPRICED = "UNPRICED";
    public static final String STATE_PRICED = "PRICED";

    private final OssModelPriceStore store;
    private final ServiceInstanceRepository instanceRepository;
    private final ModelProviderRepository providerRepository;
    private final ServiceConfigRepository serviceConfigRepository;
    private final InstanceCircuitBreakerRepository circuitBreakerRepository;
    private final InstanceRateLimitRepository rateLimitRepository;

    public OssModelPriceService(final OssModelPriceStore store,
                                final ServiceInstanceRepository instanceRepository,
                                final ModelProviderRepository providerRepository,
                                final ServiceConfigRepository serviceConfigRepository,
                                final InstanceCircuitBreakerRepository circuitBreakerRepository,
                                final InstanceRateLimitRepository rateLimitRepository) {
        this.store = store;
        this.instanceRepository = instanceRepository;
        this.providerRepository = providerRepository;
        this.serviceConfigRepository = serviceConfigRepository;
        this.circuitBreakerRepository = circuitBreakerRepository;
        this.rateLimitRepository = rateLimitRepository;
    }

    /** 全部价表行（含停用）。 */
    public List<OssModelPriceDTO> listAll() {
        return store.findAll().stream().map(this::toDTO).toList();
    }

    /** 单价目录：已接入厂商模型 × OSS 价表合并，一行一个模型。 */
    public List<OssModelPriceCatalogItemDTO> catalog() {
        final Map<String, OssModelPriceStore.PriceRow> priceIndex = new HashMap<>();
        for (final OssModelPriceStore.PriceRow row : store.findAll()) {
            if (row.modelName() != null) {
                priceIndex.put(row.modelName(), row);
            }
        }

        final Map<Long, String> providerNames = new LinkedHashMap<>();
        for (final ModelProviderEntity provider : providerRepository.findAll()) {
            providerNames.put(provider.getId(), provider.getName());
        }
        final Map<Long, String> serviceTypeByConfigId = new HashMap<>();
        for (final ServiceConfigEntity cfg : serviceConfigRepository.findAll()) {
            serviceTypeByConfigId.put(cfg.getId(), cfg.getServiceType());
        }

        final Map<String, List<String>> providersByModel = new LinkedHashMap<>();
        final Map<String, String> serviceTypeByModel = new LinkedHashMap<>();
        final Map<String, Long> instanceIdByModel = new LinkedHashMap<>();
        for (final ServiceInstanceEntity instance : instanceRepository.findAll()) {
            final String name = instance.getInstanceName();
            if (name == null || name.isBlank()) {
                continue;
            }
            instanceIdByModel.putIfAbsent(name, instance.getId());
            final String providerName = instance.getProviderId() == null
                    ? null : providerNames.get(instance.getProviderId());
            final List<String> names = providersByModel.computeIfAbsent(name, k -> new ArrayList<>());
            if (providerName != null && !providerName.isBlank() && !names.contains(providerName)) {
                names.add(providerName);
            }
            final String serviceType = serviceTypeByConfigId.get(instance.getServiceConfigId());
            if (serviceType != null && !serviceType.isBlank()) {
                serviceTypeByModel.putIfAbsent(name, serviceType);
            }
        }

        final List<OssModelPriceCatalogItemDTO> items = new ArrayList<>(providersByModel.size());
        for (final Map.Entry<String, List<String>> entry : providersByModel.entrySet()) {
            final String modelName = entry.getKey();
            final Long repInstanceId = instanceIdByModel.get(modelName);
            final boolean cbEnabled = repInstanceId != null
                    && circuitBreakerRepository.findByInstanceId(repInstanceId)
                            .map(e -> Boolean.TRUE.equals(e.getEnabled())).orElse(false);
            final boolean rlEnabled = repInstanceId != null
                    && rateLimitRepository.findByInstanceId(repInstanceId)
                            .map(e -> Boolean.TRUE.equals(e.getEnabled())).orElse(false);
            items.add(buildItem(modelName, String.join("、", entry.getValue()),
                    serviceTypeByModel.get(modelName), repInstanceId, cbEnabled, rlEnabled,
                    priceIndex.get(modelName)));
        }
        return items;
    }

    /** 按模型名 upsert（¥/K，三价各自落列）。 */
    @Transactional
    public OssModelPriceDTO upsert(final String modelName, final OssModelPriceUpsertRequest request,
                                   final String operator) {
        if (request == null) {
            throw ApiException.of("OSS_MODEL_PRICE_INVALID", "请求体不能为空");
        }
        final OssModelPriceStore.PriceRow row = store.upsert(new OssModelPriceStore.Upsert(
                modelName, request.getServiceType(), request.getPriceInput(), request.getPriceOutput(),
                request.getPriceCache(), request.getCurrency(), request.getEnabled(), request.getDescription()));
        log.info("OSS 基础价已保存 model={} operator={}", modelName, operator);
        return toDTO(row);
    }

    /** 删除单价行（该模型回到未定价）。 */
    @Transactional
    public void delete(final String modelName, final String operator) {
        store.delete(modelName);
        log.info("OSS 基础价已删除 model={} operator={}", modelName, operator);
    }

    private OssModelPriceDTO toDTO(final OssModelPriceStore.PriceRow row) {
        final boolean priced = row.fullyPriced()
                && !(row.priceInput().signum() == 0 && row.priceOutput().signum() == 0);
        return OssModelPriceDTO.builder()
                .modelName(row.modelName())
                .serviceType(row.serviceType())
                .enabled(row.enabled())
                .description(row.description())
                .priceInput(row.priceInput())
                .priceOutput(row.priceOutput())
                .priceCache(row.priceCache() == null ? BigDecimal.ZERO : row.priceCache())
                .currency(row.currency())
                .pricingState(priced ? STATE_PRICED : STATE_UNPRICED)
                .build();
    }

    private static OssModelPriceCatalogItemDTO buildItem(
            final String modelName, final String providerName, final String serviceType,
            final Long instanceId, final boolean cbEnabled, final boolean rlEnabled,
            final OssModelPriceStore.PriceRow price) {
        final boolean priced = price != null && price.fullyPriced()
                && !(price.priceInput().signum() == 0 && price.priceOutput().signum() == 0);
        return OssModelPriceCatalogItemDTO.builder()
                .modelName(modelName)
                .kind(OssModelPriceCatalogItemDTO.KIND_PROVIDER_MODEL)
                .providerName(providerName)
                .serviceType(serviceType)
                .instanceId(instanceId)
                .circuitBreakerEnabled(cbEnabled)
                .rateLimitEnabled(rlEnabled)
                .hasPrice(price != null)
                .priceInput(price != null && price.priceInput() != null ? price.priceInput() : BigDecimal.ZERO)
                .priceOutput(price != null && price.priceOutput() != null ? price.priceOutput() : BigDecimal.ZERO)
                .priceCache(price != null && price.priceCache() != null ? price.priceCache() : BigDecimal.ZERO)
                .currency(price != null && price.currency() != null ? price.currency() : "CNY")
                .pricingState(price == null ? STATE_UNPRICED : (priced ? STATE_PRICED : STATE_UNPRICED))
                .enabled(price == null || price.enabled())
                .description(price != null ? price.description() : null)
                .build();
    }
}
