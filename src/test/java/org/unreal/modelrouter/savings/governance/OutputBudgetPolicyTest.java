package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.lenient;

/**
 * T1.2 S3b 输出预算策略单测（策略层）。
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
class OutputBudgetPolicyTest {

    @Mock
    private ObjectProvider<SavingsProperties> propertiesProvider;

    private SavingsProperties properties;
    private OutputBudgetPolicy policy;

    @BeforeEach
    void setUp() {
        properties = new SavingsProperties();
        lenient().when(propertiesProvider.getIfAvailable()).thenReturn(properties);
        policy = new OutputBudgetPolicy(propertiesProvider);
    }

    @Test
    @DisplayName("验收④：开关关闭时恒不注入（返回 null）")
    void disabledShouldReturnNull() {
        properties.setOutputMaxTokensByTask(Map.of("summarize", 512));
        properties.setOutputMaxTokensByTaskEnabled(false);
        assertNull(policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "summarize"));
    }

    @Test
    @DisplayName("未携带 taskType / 空白 → 不注入")
    void blankTaskTypeShouldReturnNull() {
        properties.setOutputMaxTokensByTaskEnabled(true);
        properties.setOutputMaxTokensByTask(Map.of("summarize", 512));
        assertNull(policy.maxTokens(ModelServiceRegistry.ServiceType.chat, null));
        assertNull(policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "  "));
    }

    @Test
    @DisplayName("creative 类只提示不注入（不强加硬上限）")
    void creativeShouldNotInject() {
        properties.setOutputMaxTokensByTaskEnabled(true);
        properties.setOutputMaxTokensByTask(Map.of("creative", 2048));
        assertNull(policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "creative"));
        assertNull(policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "CREATIVE"));
    }

    @Test
    @DisplayName("摘要/分类/抽取命中配置 → 返回硬上限")
    void configuredTaskTypesShouldReturnCap() {
        properties.setOutputMaxTokensByTaskEnabled(true);
        properties.setOutputMaxTokensByTask(Map.of("summarize", 512, "classify", 64, "extract", 256));
        assertEquals(512, policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "summarize"));
        assertEquals(64, policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "classify"));
        assertEquals(256, policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "extract"));
    }

    @Test
    @DisplayName("未配置的 taskType → 不注入（保守）")
    void unconfiguredTaskTypeShouldReturnNull() {
        properties.setOutputMaxTokensByTaskEnabled(true);
        properties.setOutputMaxTokensByTask(Map.of("summarize", 512));
        assertNull(policy.maxTokens(ModelServiceRegistry.ServiceType.chat, "unknown-task"));
    }

    @Test
    @DisplayName("isCreative 判定大小写不敏感，null 安全")
    void isCreativeShouldBeCaseInsensitive() {
        assertTrue(OutputBudgetPolicy.isCreative("creative"));
        assertTrue(OutputBudgetPolicy.isCreative(" Creative "));
        assertFalse(OutputBudgetPolicy.isCreative("summarize"));
        assertFalse(OutputBudgetPolicy.isCreative(null));
    }
}
