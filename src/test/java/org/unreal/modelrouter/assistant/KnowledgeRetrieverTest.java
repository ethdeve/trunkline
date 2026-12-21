/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeHit;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever.CatalogEntry;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;

import java.util.List;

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

    @Test
    void roleRuleLineMustNotLeakIntoPromptBody() {
        // 现场缺陷回归：平台超管问「多租户怎么建」，AI 曾把正文里的角色不符口径规则原文照抄输出。
        // 企业形态 + 平台超管，FU-settings-tenants 应可见，但正文/denyMessage 必须分离。
        final RetrievalResult r = retriever.retrieve("多租户怎么建", "admin", true, true);
        final KnowledgeHit hit = r.visibleHits().stream()
                .filter(h -> "FU-settings-tenants".equals(h.id()))
                .findFirst().orElseThrow();
        assertFalse(hit.body().contains("角色不符口径"), "元规则标记不得进入 prompt 正文");
        assertFalse(hit.body().contains("不得给出本功能点"), "条件指令不得进入 prompt 正文");
        assertFalse(hit.body().contains("请联系平台运维方处理"), "越权兜底文案不得进入 prompt 正文");
        assertFalse(hit.denyMessage().isBlank(), "denyMessage 仍须正确抽取，供越权兜底使用");
    }

    @Test
    void denyMessageMustBePureAnswerNotRuleText() {
        // 角色不符口径抽值须只取「回答：」后的纯答复，不得把「提问者…不得给出…」规则原文吐给用户。
        final RetrievalResult r = retriever.retrieve("多租户怎么建", "user", false, true);
        assertTrue(r.filteredIds().contains("FU-settings-tenants"), "普通用户应被越界过滤");
        assertTrue(r.filteredMessages().stream().anyMatch(m -> m.contains("请联系平台运维方处理")),
                "越权兜底纯答复仍须正常下发");
        assertFalse(r.filteredMessages().stream().anyMatch(m -> m.contains("不得给出本功能点")),
                "内部规则指令不得出现在越权兜底文案");
        assertFalse(r.filteredMessages().stream().anyMatch(m -> m.contains("回答：")),
                "兜底文案不得残留「回答：」等规则标记");
    }

    @Test
    void enterpriseOnlyInOssMustSayEditionNotRole() {
        // OSS 形态问企业专属功能：应说「企业版专属」，不能拿「角色不符」兜底糊弄。
        final RetrievalResult r = retriever.retrieve("多租户怎么建", "admin", true, false);
        assertTrue(r.filteredIds().contains("FU-settings-tenants"), "OSS 形态企业专属单元应被过滤");
        assertTrue(r.filteredMessages().stream().anyMatch(m -> m.contains("企业版专属")),
                "须给企业版专属形态兜底文案");
        assertFalse(r.filteredMessages().stream().anyMatch(m -> m.contains("平台超管专属功能")),
                "不得误用角色不符兜底");
    }

    @Test
    void synonymMustRecoverParaphrasedQuestion() {
        // P0 止血：用户口语「租户怎么添加」与登记锚点「开租户」字面不一致，
        // 归一化后须补回召回（此前纯 2-gram 断裂，连 LLM 都看不到）。
        final RetrievalResult r = retriever.retrieve("租户怎么添加", "admin", true, true);
        assertTrue(r.visibleHits().stream().anyMatch(h -> "FU-settings-tenants".equals(h.id())),
                "同义问法须经归一化召回 FU-settings-tenants");
    }

    @Test
    void retrieveByIdsMustReuseSameVisibilityFilter() {
        // P1 路由的 ID 组装必须与字面检索共用同一套角色/形态过滤，绝不绕过第二道墙
        final RetrievalResult ok = retriever.retrieveByIds(
                List.of("FU-settings-tenants", "NOT-EXIST"), "admin", true, true);
        assertTrue(ok.hit(), "按 ID 组装须标记命中");
        assertTrue(ok.visibleHits().stream().anyMatch(h -> "FU-settings-tenants".equals(h.id())),
                "超管可见单元须进入 prompt");
        assertTrue(ok.allowedRefs().contains("FU-settings-tenants"), "合法引用集须含该单元");

        final RetrievalResult denied = retriever.retrieveByIds(
                List.of("FU-settings-tenants"), "user", false, true);
        assertTrue(denied.visibleHits().isEmpty(), "越界单元不得进入 prompt");
        assertTrue(denied.filteredIds().contains("FU-settings-tenants"), "越界须留痕走无权兜底");
    }

    @Test
    void topFilteredMustPruneVisibleHits() {
        // 主格越界剪枝：租户问法的最高分命中是企业专属单元，旁支可见单元不得进 prompt，
        // 否则 LLM 拿旁支含糊作答（现场缺陷）；反过来「日志在哪看」主格可见，旁支越界不得误伤。
        final RetrievalResult tenant = retriever.retrieve("租户怎么添加", "admin", true, false);
        assertTrue(tenant.visibleHits().isEmpty(), "越界主格命中时旁支可见单元须剪枝");
        assertTrue(tenant.filteredIds().contains("FU-settings-tenants"), "越界主格须留痕");

        final RetrievalResult logs = retriever.retrieve("日志在哪看", "admin", true, false);
        assertTrue(logs.visibleHits().stream().anyMatch(h -> "FU-settings-audit-versions".equals(h.id())),
                "主格可见时旁支越界不得盖掉正确回答");
    }

    @Test
    void suggestMustOfferConcreteMenuEntries() {
        // 兜底改造：未命中也要给「功能名 + 菜单路径」候选，不再干说「换个说法」
        final List<CatalogEntry> s = retriever.suggest("租户怎么添加", "admin", true, true);
        assertFalse(s.isEmpty(), "须给出候选功能");
        assertTrue(s.stream().anyMatch(e -> "FU-settings-tenants".equals(e.id())),
                "候选须包含最相关的租户管理");
        assertTrue(s.stream().allMatch(e -> e.title() != null && e.menuPath() != null),
                "候选须带标题与菜单路径");
    }
}
