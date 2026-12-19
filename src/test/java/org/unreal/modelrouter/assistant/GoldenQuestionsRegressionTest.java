/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.assistant.retrieval.KnowledgeRetriever;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 黄金提问实测（方案 §9 验收 0）：逐条跑 golden-questions.yml 正面问句，
 * 断言检索引擎用真实 classpath 知识库能字面命中期望单元/场景。
 *
 * <p>与门禁脚本同样本，但门禁是 Python 字面判定，本测的是<b>运行时 Java 检索器</b>——
 * 两者都过才能证明"库里有、AI 问得到"。角色用 admin+OPS 场景（覆盖面最广），
 * 专门验证召回层不因角色过滤把合法主格剔掉。</p>
 *
 * @author Trunkline Team
 */
class GoldenQuestionsRegressionTest {

    private static KnowledgeRetriever retriever;

    // 问句 | 期望命中的主格（与 golden-questions.yml 一致）
    private static final String[][] GOLDEN = {
            {"我登录进来第一步该干啥", "SC-first-steps"},
            {"怎么添加一家厂商的模型", "FU-providers"},
            {"员工说密钥不能用，额度是不是不够", "FU-all-keys"},
            {"如何开启高阶计价功能", "FU-settings-global"},
            {"某次调用失败了，想看是哪个模型出的错", "FU-observability"},
            {"配置改了半天没生效，是不是要重启", "FU-settings-global"},
            {"我想让 AI 帮我接入模型，能不能自动配好", "FU-quick-start"},
            {"账单里的价格和实际扣费对不上", "FU-my-bills"},
            {"怎么给员工发 API key", "FU-all-keys"},
            {"老观测页的链接打不开了", "FU-observe"},
            {"哪个模型挂了，现在什么坏了", "FU-status-monitoring"},
            {"点了菜单跳到 403 没权限，怎么申请", "FU-forbidden"},
            {"从零接入供应商完整步骤", "SC-onboard-provider"},
            {"不知道选哪个模型怎么办", "FU-model-capabilities"},
            {"全公司这个月用了多少", "FU-team"},
            {"新员工要开账号", "FU-settings-accounts"},
            {"谁改的配置想查操作记录", "FU-settings-audit-versions"},
            {"进不去系统一直跳初始化", "FU-setup"},
            {"登录完跳错地方", "FU-login"},
            {"文档打不开", "FU-docs"},
            {"keys 和 all-keys 是不是同一个", "FU-keys"},
            {"员工额度从哪改", "FU-quota"},
            {"工具里不知道填什么", "FU-guide"},
            {"哪些模型能画图", "FU-model-categories"},
            {"接私有模型", "FU-protocol-adapters"},
            {"密钥丢了还能找回来吗", "FU-my-keys"},
            {"这个月还剩多少额度", "FU-my-quota"},
            {"密钥怎么配到我的工具里", "FU-quickstart"},
            {"想先试一句看看效果", "FU-playground"},
            {"在模型配置聚合页找不到提示词模板", "FU-settings-model-config"},
            {"许可证在哪看", "FU-settings-enterprise"},
            {"管理员怎么建虚拟模型池", "FU-model-pools"},
            {"路由规则不生效怎么排查", "FU-strategy"},
            {"平台超管第一屏在哪", "FU-overview"},
            {"租户隔离怎么验证", "FU-settings-tenants"},
            {"按租户看用量的总览在哪", "FU-settings-enterprise-usage"},
            // 第七轮补：入门/成本类泛化问法（现场反馈"系统怎么用""如何配置省成本"答不上来）
            {"系统怎么用", "SC-first-steps"},
            {"这系统怎么用", "SC-first-steps"},
            {"如何配置省成本", "SC-cost-saving"},
            {"怎么省钱", "SC-cost-saving"},
            {"怎么降低成本", "SC-cost-saving"},
            // 第八轮补：正文写了但 index.yml 未登记 alias 的功能（根治：检索器扫正文自动锚点）
            {"供应商模板怎么配置", "FU-settings-model-config"},
            {"模板没有怎么办", "FU-settings-model-config"},
            {"在哪添加供应商模板", "FU-settings-model-config"},
            // 配置键语义：改它会怎样类问句须命中键说明单元（含完整键串的问句）
            {"把任务成本归因调整后会有什么影响", "FU-savings-keys"},
            {"语义缓存命中上限调大会怎样", "FU-savings-keys"},
            {"trunkline.savings.governance.kill-switch.feature 改了会怎样", "FU-savings-keys"},
            {"AI助手每分钟调用上限是什么意思", "FU-assistant-keys"},
            // 第九轮补：V21 基础价下沉 OSS 后的知识修订（金额口径 basicPricing、社区版配价入口）
            {"社区版怎么配价格", "FU-providers"},
            {"基础价在哪配", "FU-providers"},
    };

    @BeforeAll
    static void setUp() {
        retriever = new KnowledgeRetriever();
        retriever.load();
    }

    @Test
    void allGoldenQuestionsMustHitExpectedUnit() {
        final List<String> misses = new ArrayList<>();
        for (final String[] qa : GOLDEN) {
            // 企业用量总览是 AUDITOR 专属单元（golden-questions 负例亦按 auditor 放行），
            // 其余问句用 admin+全局作用域+企业形态（覆盖面最广）检索。
            final boolean auditorCase = "FU-settings-enterprise-usage".equals(qa[1]);
            final RetrievalResult r = auditorCase
                    ? retriever.retrieve(qa[0], "auditor", false, true)
                    : retriever.retrieve(qa[0], "admin", true, true);
            final boolean hit = r.visibleHits().stream().anyMatch(h -> h.id().equals(qa[1]))
                    || r.expandedIds().contains(qa[1]);
            if (!hit) {
                misses.add(qa[0] + " → 期望 " + qa[1]
                        + "（实际可见=" + r.visibleHits().stream().map(h -> h.id()).toList()
                        + " 过滤=" + r.filteredIds() + "）");
            }
        }
        assertTrue(misses.isEmpty(), "黄金提问未命中：\n" + String.join("\n", misses));
    }

    @Test
    void scenariosMustBeLoadedAndRetrievable() {
        final RetrievalResult r = retriever.retrieve("我登录进来第一步该干啥", "user", false, false);
        assertTrue(r.visibleHits().stream().anyMatch(h -> h.id().equals("SC-first-steps")),
                "场景条目 SC-first-steps 须能被员工命中（方案 §9 验收 0 角色分叉）");
    }

    @Test
    void goldenQuestionCountMustMatchContract() {
        assertTrue(GOLDEN.length >= 36, "黄金提问实测集须覆盖 36 条（当前 " + GOLDEN.length + "）");
    }
}
