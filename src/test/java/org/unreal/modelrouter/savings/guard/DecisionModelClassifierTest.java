package org.unreal.modelrouter.savings.guard;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T4.3 S4b 决策模型分类器测试（验收①③④）.
 */
@DisplayName("T4.3 决策模型分类器测试")
class DecisionModelClassifierTest {

    private SavingsProperties props;
    private RuleDecisionClassifier rule;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(final T value) {
        final ObjectProvider<T> p = mock(ObjectProvider.class);
        lenient().when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    @BeforeEach
    void setUp() {
        props = new SavingsProperties();
        rule = new RuleDecisionClassifier();
    }

    private static DecisionContext ctx() {
        return new DecisionContext("t1", "a-model", "b-model", 1000, 0, 100,
                null, null, "reasoning", Map.of());
    }

    @Test
    @DisplayName("默认 classifier=rule → 不启用决策模型，规则分类器零成本")
    void defaultUsesRule() {
        final DecisionModelClassifier classifier =
                new DecisionModelClassifier(provider(null), props, rule);
        assertFalse(classifier.isEnabled());
        assertEquals(rule.classify(ctx()).verdict(), classifier.classify(ctx()).verdict(),
                "默认应委托规则分类器");
    }

    @Test
    @DisplayName("classifier=decision-model 但无推理通道 → 零外部调用，回落规则")
    void noClientFallsBack() {
        props.setClassifier("decision-model");
        final DecisionModelClassifier classifier =
                new DecisionModelClassifier(provider(null), props, rule);
        assertTrue(classifier.isEnabled());
        assertEquals(rule.classify(ctx()).verdict(), classifier.classify(ctx()).verdict());
    }

    @Test
    @DisplayName("决策模型给 DENY → 采用；锁版本传 model_version（非 alias）")
    void modelDecisionUsed() {
        props.setClassifier("decision-model");
        props.setBillPriceTableVersion("v3.2.1-locked");
        props.setClassifierEndpoint("http://internal/decide");
        final DecisionModelClassifier.DecisionModelClient client = (ctx, version, endpoint) -> {
            assertEquals("v3.2.1-locked", version, "须传锁版本，不用 alias");
            assertEquals("http://internal/decide", endpoint, "端点须来自可配置值，不写死路径");
            return Optional.of(Classification.deny("MODEL_DENY", Classification.ComplexityContext.empty()));
        };
        final DecisionModelClassifier classifier =
                new DecisionModelClassifier(provider(client), props, rule);
        final Classification result = classifier.classify(ctx());
        assertEquals(Classification.Verdict.DENY, result.verdict());
        assertEquals("MODEL_DENY", result.reason());
    }

    @Test
    @DisplayName("决策模型异常 / empty → 回落规则（fail-safe）")
    void modelFailureFallsBack() {
        props.setClassifier("decision-model");
        final DecisionModelClassifier.DecisionModelClient throwing = (ctx, v, e) -> {
            throw new IllegalStateException("model down");
        };
        assertEquals(rule.classify(ctx()).verdict(),
                new DecisionModelClassifier(provider(throwing), props, rule).classify(ctx()).verdict());

        final DecisionModelClassifier.DecisionModelClient empty = (ctx, v, e) -> Optional.empty();
        assertEquals(rule.classify(ctx()).verdict(),
                new DecisionModelClassifier(provider(empty), props, rule).classify(ctx()).verdict());
    }
}
