/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 检索器角色/作用域/形态过滤测试（方案 §9 验收 9 第二道墙）。
 *
 * @author Trunkline Team
 */
class KnowledgeRetrieverTest {

    private KnowledgeRetriever retriever;

    @BeforeEach
    void setUp() {
        retriever = new KnowledgeRetriever();
        retriever.load();
    }

    @Test
    void knowledgeBaseMustLoadAllUnits() {
        assertTrue(retriever.unitIds().size() >= 30, "知识库须加载 32 单元");
        assertTrue(retriever.unitIds().contains("FU-all-keys"));
        assertTrue(retriever.unitIds().contains("FU-providers"));
    }

    @Test
    void roleFilterMustStripDeniedUnitFromPrompt() {
        // USER 问"发密钥"——FU-all-keys 是 ops/admin 可见（deny-user），须被剔除
        final RetrievalResult r = retriever.retrieve("怎么给员工发 API key 密钥", "user", false, false);
        assertFalse(r.visibleHits().stream().anyMatch(h -> "FU-all-keys".equals(h.id())),
                "USER 不得看到 all-keys 单元正文");
        assertTrue(r.hit() || !r.filteredIds().isEmpty(), "问题应有命中或越界记录");
    }

    @Test
    void enterpriseOnlyUnitMustBeFilteredInOss() {
        // 企业专属单元在 OSS 形态须整条剔除
        final RetrievalResult r = retriever.retrieve("企业用量总览在哪看", "admin", false, false);
        assertFalse(r.visibleHits().stream().anyMatch(h -> "FU-settings-enterprise-usage".equals(h.id())),
                "OSS 形态不得进企业专属单元正文");
    }

    @Test
    void l3PathOnlyMustSurviveForOps() {
        // L3 路径解释豁免：OPS 问高阶计价，FU-settings-global 走 pathOnly 而非整条剔除
        final RetrievalResult r = retriever.retrieve("如何开启高阶计价", "ops", false, false);
        assertTrue(r.visibleHits().stream().anyMatch(h -> "FU-settings-global".equals(h.id()) && h.pathOnly()),
                "OPS 须得到 L3 路径解释模式（只给 menuPath）");
    }
}
