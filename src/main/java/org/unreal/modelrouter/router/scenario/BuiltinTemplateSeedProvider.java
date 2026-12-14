/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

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
 * 内置模板种子源：classpath scenario-templates.json（4 条基线）。普通类、非 bean。
 *
 * @author Trunkline Team
 */
public class BuiltinTemplateSeedProvider {

    private static final Logger logger = LoggerFactory.getLogger(BuiltinTemplateSeedProvider.class);
    private static final String RESOURCE = "data/scenario-templates.json";

    private final ObjectMapper objectMapper;
    private final List<ScenarioTemplate> cache;

    public BuiltinTemplateSeedProvider(final ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.cache = loadInternal();
    }

    public List<ScenarioTemplate> load() {
        return cache;
    }

    private List<ScenarioTemplate> loadInternal() {
        final ClassPathResource resource = new ClassPathResource(RESOURCE);
        if (!resource.exists()) {
            logger.warn("内置模板种子文件缺失({})", RESOURCE);
            return Collections.emptyList();
        }
        try (InputStream in = resource.getInputStream()) {
            final JsonNode root = objectMapper.readTree(in);
            final JsonNode templates = root.get("templates");
            if (templates == null || !templates.isArray()) {
                return Collections.emptyList();
            }
            final List<ScenarioTemplate> list = new ArrayList<>();
            for (JsonNode node : templates) {
                try {
                    final ScenarioTemplate t = objectMapper.treeToValue(node, ScenarioTemplate.class);
                    if (t != null && t.getId() != null) {
                        list.add(t);
                    }
                } catch (Exception e) {
                    logger.warn("跳过非法内置模板条目: {}", node.path("id").asText("?"));
                }
            }
            logger.info("内置模板种子加载完成：{} 条", list.size());
            return Collections.unmodifiableList(list);
        } catch (Exception e) {
            logger.warn("内置模板种子加载失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }
}
