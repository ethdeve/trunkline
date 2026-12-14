/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 内置画像种子源：classic classpath JSON（19 条基线），只用于首次补种与 DB 故障兜底。
 *
 * <p>普通类、非 Spring bean——由 {@link CompositeProfileProvider} 构造持有。fail-soft：
 * JSON 缺失/损坏只告警、返回空列表，绝不阻断启动。</p>
 *
 * @author Trunkline Team
 */
public class BuiltinProfileSeedProvider {

    private static final Logger logger = LoggerFactory.getLogger(BuiltinProfileSeedProvider.class);
    private static final String RESOURCE = "data/model-capability-profiles.json";

    private final ObjectMapper objectMapper;
    private final List<ModelCapabilityProfile> cache;

    public BuiltinProfileSeedProvider(final ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.cache = loadInternal();
    }

    public List<ModelCapabilityProfile> load() {
        return cache;
    }

    private List<ModelCapabilityProfile> loadInternal() {
        final ClassPathResource resource = new ClassPathResource(RESOURCE);
        if (!resource.exists()) {
            logger.warn("内置画像种子文件缺失({})，跳过补种", RESOURCE);
            return Collections.emptyList();
        }
        try (InputStream in = resource.getInputStream()) {
            final JsonNode root = objectMapper.readTree(in);
            final JsonNode profiles = root.get("profiles");
            if (profiles == null || !profiles.isArray()) {
                logger.warn("内置画像种子文件缺少 profiles 数组");
                return Collections.emptyList();
            }
            final List<ModelCapabilityProfile> list = new ArrayList<>();
            for (JsonNode node : profiles) {
                try {
                    final ModelCapabilityProfile p = objectMapper.treeToValue(node, ModelCapabilityProfile.class);
                    if (p != null && p.getCanonicalId() != null) {
                        list.add(p);
                    }
                } catch (Exception e) {
                    logger.warn("跳过非法内置画像条目: {}", node.path("canonicalId").asText("?"));
                }
            }
            logger.info("内置画像种子加载完成：{} 条", list.size());
            return Collections.unmodifiableList(list);
        } catch (Exception e) {
            logger.warn("内置画像种子加载失败，跳过：{}", e.getMessage());
            return Collections.emptyList();
        }
    }
}
