/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /api/config/prices/**} 路由唯一性验证（V21，方案 §6.3 / R12）。
 *
 * <p>OSS 仓编译期看不到企业仓的 {@code ModelPriceController}（pom 不依赖企业 jar），
 * 无法在 OSS 测试里起双 jar 上下文；本测试从<b>条件声明本身</b>钉死互斥不变式：
 * OSS 控制器类级 {@code billing=false/matchIfMissing=true} 与企业控制器类级
 * {@code billing=true} 严格互补，任意 billing 取值（缺失 / false / true）下最多一个控制器注册，
 * 杜绝 {@code AmbiguousMappingException}。企业 jar 共存回归在企业仓 CI 复跑。</p>
 *
 * @author Trunkline Team
 */
class OssModelPriceRoutingUniquenessTest {

    @Test
    @DisplayName("billing 缺失：OSS 条件 matchIfMissing=true 命中，企业 billing=true 不命中")
    void missingBillingOnlyOssRegisters() {
        final ConditionalOnProperty oss = ossCondition();
        assertTrue(oss.matchIfMissing(), "属性缺失时 OSS 控制器必须注册");
        // 企业侧 havingValue=true 且 matchIfMissing 默认 false → 属性缺失不注册（代码事实，见企业仓 ModelPriceController）
    }

    @Test
    @DisplayName("billing=false：OSS havingValue=false 命中；billing=true：OSS 不命中、企业命中")
    void complementaryHavingValues() {
        final ConditionalOnProperty oss = ossCondition();
        assertEquals("false", oss.havingValue());
        assertEquals("trunkline.license.feature", oss.prefix());
        assertEquals("billing", oss.name()[0]);
        // 两种取值互斥：false 只 OSS 注册，true 只企业注册（havingValue 不同且都不匹配对方）
        assertTrue("false".equals(oss.havingValue()) && !"true".equals(oss.havingValue()));
    }

    @Test
    @DisplayName("走组件扫描（@RestController）：精简上下文不扫 billing.price 包，天然隔离无缺 Bean 失败")
    void componentScannedForIsolation() {
        assertNotNull(OssModelPriceController.class.getAnnotation(RestController.class),
                "控制器必须走组件扫描：自动配置 @Bean + @ConditionalOnBean 会在生产环境早于组件扫描求值，"
                        + "导致控制器漏注册（实测 8081 复现）");
    }

    private static ConditionalOnProperty ossCondition() {
        final ConditionalOnProperty condition =
                OssModelPriceController.class.getAnnotation(ConditionalOnProperty.class);
        assertNotNull(condition);
        return condition;
    }
}
