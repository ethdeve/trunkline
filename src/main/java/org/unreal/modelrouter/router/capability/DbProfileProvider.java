/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.unreal.modelrouter.persistence.jpa.entity.ModelCapabilityProfileEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ModelCapabilityProfileRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * DB 画像数据源（V19 表为事实源）：普通类、非 bean，由 Composite 构造持有。
 *
 * <p>本地快照 TTL 30s；DB 短暂不可用时保留最后快照 fail-soft；广播/写操作通过
 * {@link #clearSnapshot()} 由 Composite 调用。实体→领域模型转换集中在此处。</p>
 *
 * @author Trunkline Team
 */
public class DbProfileProvider {

    private static final Logger logger = LoggerFactory.getLogger(DbProfileProvider.class);
    private static final long TTL_MS = 30_000L;
    private static final TypeReference<List<String>> LIST_STRINGS = new TypeReference<>() { };

    private final ModelCapabilityProfileRepository repository;
    private final ObjectMapper objectMapper;
    private volatile List<ModelCapabilityProfile> snapshot;
    private volatile long snapshotAt;
    private volatile boolean lastLoadFailed;

    public DbProfileProvider(final ModelCapabilityProfileRepository repository,
                             final ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.snapshot = Collections.emptyList();
        this.snapshotAt = 0L;
    }

    /** 画像列表（启用行）；TTL 内命中本地快照，过期/失效后重读 DB。 */
    public List<ModelCapabilityProfile> load() {
        final long now = System.currentTimeMillis();
        List<ModelCapabilityProfile> current = snapshot;
        if (current != null && now - snapshotAt < TTL_MS) {
            return current;
        }
        synchronized (this) {
            // 首次页面加载时 facets/list 并发 load：本线程在块外读到的是“旧引用”
            // （启动期往往是空列表），等待锁期间另一线程可能已写入新快照并刷新 snapshotAt。
            // 若这里复用块外的 current 做二次检查，就会把“别人刚填好的新快照 + 刚刷新的时间戳”
            // 误判成“我已命中缓存”，把旧的空引用直接返回 —— 正是首开空数据的根因。
            // 必须在锁内重新读取共享快照，再判 TTL。
            current = snapshot;
            if (current != null && System.currentTimeMillis() - snapshotAt < TTL_MS) {
                return current;
            }
            try {
                final List<ModelCapabilityProfile> loaded = new ArrayList<>();
                for (ModelCapabilityProfileEntity e : repository.findAllByEnabledTrue()) {
                    final ModelCapabilityProfile p = toModel(e);
                    if (p != null) {
                        loaded.add(p);
                    }
                }
                current = Collections.unmodifiableList(loaded);
                snapshot = current;
                // 空结果不计入有效快照：启动期补种事务提交前若有并发 load 读到空库，
                // 缓存空快照会让首次访问在 TTL(30s) 内一直返回空（种子明明已入库）。
                // 空结果保持 snapshotAt=0，使下一次 load 立即重读 DB；非空结果照常缓存 TTL。
                if (loaded.isEmpty()) {
                    snapshotAt = 0L;
                } else {
                    snapshotAt = System.currentTimeMillis();
                }
                lastLoadFailed = false;
            } catch (Exception e) {
                // DB 短暂不可用：保留最后快照 fail-soft
                lastLoadFailed = true;
                logger.warn("画像库读取失败，沿用最后快照（{} 条）: {}",
                        current == null ? 0 : current.size(), e.getMessage());
            }
        }
        return current == null ? Collections.emptyList() : current;
    }

    /** 清本地快照（写操作/广播事件触发），下次 load 重读 DB。 */
    public void clearSnapshot() {
        snapshotAt = 0L;
    }

    /** 最近一次 DB 读取是否异常（v1.8：只有异常才允许内置兜底，正常空库须尊重运营清空）。 */
    public boolean isLastLoadFailed() {
        return lastLoadFailed;
    }

    /** 全量启用行原始实体（管理端用，绕过快照）。 */
    public List<ModelCapabilityProfileEntity> loadEntities() {
        return repository.findAllByEnabledTrue();
    }

    private ModelCapabilityProfile toModel(final ModelCapabilityProfileEntity e) {
        final ModelCapabilityProfile p = new ModelCapabilityProfile();
        p.setCanonicalId(e.getCanonicalId());
        p.setModelId(e.getModelId());
        p.setVendor(e.getVendor());
        p.setServiceType(e.getServiceType());
        p.setAliases(readList(e.getAliases()));
        p.setStrengths(readStrengths(e.getStrengths()));
        p.setUseCases(readList(e.getUseCases()));
        p.setFunctionCall(e.getFunctionCall());
        p.setContextWindow(e.getContextWindow());
        p.setMultimodal(e.getMultimodal());
        p.setStreaming(e.getStreaming() == null || e.getStreaming());
        p.setCost(e.getCost());
        p.setLatency(e.getLatency());
        p.setDescription(e.getDescription());
        p.setSource(e.getSource());
        return p;
    }

    private List<String> readList(final String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, LIST_STRINGS);
        } catch (Exception e) {
            logger.warn("画像 JSON 列解析失败（按空列表处理）: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    private ModelCapabilityProfile.Strengths readStrengths(final String json) {
        final ModelCapabilityProfile.Strengths s = new ModelCapabilityProfile.Strengths();
        if (json == null || json.isBlank()) {
            return s;
        }
        try {
            final JsonNode node = objectMapper.readTree(json);
            s.setCode(node.path("code").asText(ModelCapabilityProfile.UNKNOWN));
            s.setChinese(node.path("chinese").asText(ModelCapabilityProfile.UNKNOWN));
            s.setMath(node.path("math").asText(ModelCapabilityProfile.UNKNOWN));
            s.setReasoning(node.path("reasoning").asText(ModelCapabilityProfile.UNKNOWN));
        } catch (Exception e) {
            logger.warn("画像 strengths 解析失败（按 unknown 处理）: {}", e.getMessage());
        }
        return s;
    }
}
