package org.unreal.modelrouter.router.health;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.circuitbreaker.CircuitBreakerManager;
import org.unreal.modelrouter.router.model.ModelRouterProperties;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T2.5 G9 健康检查前置路由测试（验收①②③）.
 */
@DisplayName("T2.5 健康检查前置路由测试")
class HealthFirstRouterFilterTest {

    private static ModelRouterProperties.ModelInstance inst(final String id) {
        final ModelRouterProperties.ModelInstance i = new ModelRouterProperties.ModelInstance();
        i.setId(id);
        i.setBaseUrl("http://" + id + ":8000");
        return i;
    }

    @SuppressWarnings("unchecked")
    private static HealthFirstRouterFilter filter(final boolean enabled,
                                                   final CircuitBreakerManager breaker) {
        final SavingsProperties props = new SavingsProperties();
        props.setHealthFirstEnabled(enabled);
        final ObjectProvider<CircuitBreakerManager> provider = mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(breaker);
        return new HealthFirstRouterFilter(props, provider);
    }

    @Test
    @DisplayName("验收③：开关关闭时逐字节原样返回（零回归）")
    void disabledReturnsOriginal() {
        final HealthFirstRouterFilter filter = filter(false, null);
        final List<ModelRouterProperties.ModelInstance> original =
                List.of(inst("a"), inst("b"));
        final List<ModelRouterProperties.ModelInstance> result =
                filter.filter(original, i -> false);
        assertEquals(original, result, "关闭时 healthPredicate 全 false 也不剔除");
    }

    @Test
    @DisplayName("验收①：模拟不健康实例不被选中")
    void unhealthyInstanceFiltered() {
        final HealthFirstRouterFilter filter = filter(true, null);
        final ModelRouterProperties.ModelInstance a = inst("a");
        final ModelRouterProperties.ModelInstance b = inst("b");
        final List<ModelRouterProperties.ModelInstance> result =
                filter.filter(List.of(a, b), i -> "b".equals(i.getId()));
        assertEquals(1, result.size());
        assertEquals("b", result.get(0).getId());
    }

    @Test
    @DisplayName("全不健康时回退原始列表，不改变 503 语义")
    void allUnhealthyFallsBack() {
        final HealthFirstRouterFilter filter = filter(true, null);
        final List<ModelRouterProperties.ModelInstance> original = List.of(inst("a"));
        final List<ModelRouterProperties.ModelInstance> result = filter.filter(original, i -> false);
        assertEquals(original, result, "全部不健康时回退，避免误判 503");
    }

    @Test
    @DisplayName("熔断器未装配时健康判定恒 true（不误剔除）")
    void noBreakerMeansHealthy() {
        final HealthFirstRouterFilter filter = filter(true, null);
        assertTrue(filter.circuitBreakerPredicate().test(inst("a")));
    }

    @Test
    @DisplayName("验收②：降级清洗非标参数 + 注入 drop_params=true，且不改原 map")
    void dropParamsSanitizer() {
        final DropParamsSanitizer sanitizer = new DropParamsSanitizer();
        final Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("model", "gpt-4o");
        body.put("top_k", 40);
        body.put("min_p", 0.1);
        body.put("temperature", 0.7);

        final List<String> nonStd = sanitizer.nonStandardParams(body);
        assertTrue(nonStd.contains("top_k"));
        assertTrue(nonStd.contains("min_p"));
        assertFalse(nonStd.contains("temperature"));

        final Map<String, Object> cleaned = sanitizer.sanitizedBody(body);
        assertEquals(Boolean.TRUE, cleaned.get(DropParamsSanitizer.DROP_PARAMS_KEY));
        assertFalse(cleaned.containsKey("top_k"));
        assertFalse(cleaned.containsKey("min_p"));
        assertEquals(0.7, cleaned.get("temperature"));
        // 原 map 未被修改
        assertTrue(body.containsKey("top_k"));
        assertFalse(body.containsKey(DropParamsSanitizer.DROP_PARAMS_KEY));
    }

    @Test
    @DisplayName("验收③：短请求 P99 不被长请求拖高（分队列判定）")
    void queueClassification() {
        assertEquals(RequestQueueClassifier.Queue.SHORT, RequestQueueClassifier.classify(100, 0));
        assertEquals(RequestQueueClassifier.Queue.SHORT,
                RequestQueueClassifier.classify(2048, RequestQueueClassifier.DEFAULT_LONG_REQUEST_TOKENS));
        assertEquals(RequestQueueClassifier.Queue.LONG,
                RequestQueueClassifier.classify(2049, RequestQueueClassifier.DEFAULT_LONG_REQUEST_TOKENS));
        assertEquals(RequestQueueClassifier.Queue.LONG, RequestQueueClassifier.classify(5000, 1000));
    }
}
