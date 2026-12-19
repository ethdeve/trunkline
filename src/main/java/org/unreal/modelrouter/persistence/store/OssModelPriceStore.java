/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.store;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.persistence.jpa.entity.OssModelPriceEntity;
import org.unreal.modelrouter.persistence.jpa.repository.OssModelPriceRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * OSS 基础价表门面（V21，唯一读写出口）。
 *
 * <p>读路径带 60s Caffeine 缓存（计量落库热路径不每笔查库）；写时先失效再写，失败不留脏缓存。
 * 表不可读 / 查询异常一律 fail-soft 返回 empty，绝不阻断计量主流程——缺价按
 * {@code priceMissing=true} 单列，与「未定价 ≠ ¥0」不变量一致。</p>
 *
 * <p>本表本身就是价格专用域，不设 {@code RuntimeConfigStore} 那种白名单守卫。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public class OssModelPriceStore {

    private static final long CACHE_TTL_SECONDS = 60L;
    private static final long MAX_CACHE_ENTRIES = 4096L;

    /** 价表行快照（不可变，脱离 JPA 上下文安全缓存）。 */
    public record PriceRow(String modelName, String serviceType, BigDecimal priceInput, BigDecimal priceOutput,
                           BigDecimal priceCache, String currency, boolean enabled, String description) {
        /** 两主价齐全才算已定价；缓存价可缺。 */
        public boolean fullyPriced() {
            return priceInput != null && priceOutput != null;
        }
    }

    /** 写入参数（¥/千 token，6 位小数；currency 空时默认 CNY，enabled 默认 true）。 */
    public record Upsert(String modelName, String serviceType, BigDecimal priceInput, BigDecimal priceOutput,
                         BigDecimal priceCache, String currency, Boolean enabled, String description) {
    }

    private final OssModelPriceRepository repository;
    private final Cache<String, Optional<PriceRow>> cache = Caffeine.newBuilder()
            .expireAfterWrite(CACHE_TTL_SECONDS, TimeUnit.SECONDS)
            .maximumSize(MAX_CACHE_ENTRIES)
            .build();

    public OssModelPriceStore(final OssModelPriceRepository repository) {
        this.repository = repository;
    }

    /** 查单行：缓存命中直接返回；查无 → 缓存 Optional.empty（负缓存避免每笔查库）；异常 → empty 且不缓存。 */
    public Optional<PriceRow> find(final String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return Optional.empty();
        }
        try {
            return cache.get(modelName, key -> repository.findById(key).map(OssModelPriceStore::snapshot));
        } catch (final RuntimeException e) {
            log.warn("OSS 基础价表读失败 model={}: {}", modelName, e.toString());
            return Optional.empty();
        }
    }

    /** 全表列表（管理端 catalog 合并用）；异常 → 空列表。 */
    @Transactional(readOnly = true)
    public List<PriceRow> findAll() {
        try {
            return repository.findAll().stream().map(OssModelPriceStore::snapshot).toList();
        } catch (final RuntimeException e) {
            log.warn("OSS 基础价表全表读失败: {}", e.toString());
            return List.of();
        }
    }

    /** 是否存在至少一条启用且两主价齐全的行（节降价格键门禁）；异常 → false（fail-closed）。 */
    @Transactional(readOnly = true)
    public boolean hasAnyPrice() {
        try {
            return repository.existsByEnabledTrueAndPriceInputNotNullAndPriceOutputNotNull();
        } catch (final RuntimeException e) {
            log.warn("OSS 基础价表可用性判定失败: {}", e.toString());
            return false;
        }
    }

    /** 写入（upsert）：先失效再写，失败不留脏缓存；时间戳由本层手动 set（R19）。 */
    @Transactional
    public PriceRow upsert(final Upsert input) {
        if (input == null || input.modelName() == null || input.modelName().isBlank()) {
            throw ApiException.of("OSS_MODEL_PRICE_INVALID", "模型名不能为空");
        }
        invalidate(input.modelName());
        try {
            final LocalDateTime now = LocalDateTime.now();
            final OssModelPriceEntity entity = repository.findById(input.modelName())
                    .orElseGet(() -> OssModelPriceEntity.builder().modelName(input.modelName()).build());
            entity.setServiceType(input.serviceType());
            entity.setPriceInput(input.priceInput());
            entity.setPriceOutput(input.priceOutput());
            entity.setPriceCache(input.priceCache());
            entity.setCurrency(input.currency() == null || input.currency().isBlank()
                    ? "CNY" : input.currency());
            entity.setEnabled(input.enabled() == null || input.enabled());
            entity.setDescription(input.description());
            if (entity.getCreatedAt() == null) {
                entity.setCreatedAt(now);
            }
            entity.setUpdatedAt(now);
            return snapshot(repository.save(entity));
        } catch (final RuntimeException e) {
            throw ApiException.of("OSS_MODEL_PRICE_PERSIST_FAILED",
                    "OSS 基础价表写入失败 model=" + input.modelName() + ": " + e.getMessage());
        }
    }

    /** 删除单行：先失效再删。 */
    @Transactional
    public void delete(final String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return;
        }
        invalidate(modelName);
        try {
            repository.deleteById(modelName);
        } catch (final RuntimeException e) {
            log.warn("OSS 基础价表删除失败 model={}: {}", modelName, e.toString());
        }
    }

    /** 主动失效单行缓存。 */
    public void invalidate(final String modelName) {
        if (modelName != null) {
            cache.invalidate(modelName);
        }
    }

    /** 清空缓存（全表导入/批量更新后调用）。 */
    public void invalidateAll() {
        cache.invalidateAll();
    }

    private static PriceRow snapshot(final OssModelPriceEntity entity) {
        return new PriceRow(entity.getModelName(), entity.getServiceType(), entity.getPriceInput(),
                entity.getPriceOutput(), entity.getPriceCache(), entity.getCurrency(), entity.isEnabled(),
                entity.getDescription());
    }
}
