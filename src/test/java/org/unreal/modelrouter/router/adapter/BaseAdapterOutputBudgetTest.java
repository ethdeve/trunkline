package org.unreal.modelrouter.router.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.common.util.ApplicationContextProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.monitor.tracing.client.TracingWebClientFactory;
import org.unreal.modelrouter.router.adapter.checker.CapabilityChecker;
import org.unreal.modelrouter.router.adapter.error.AdapterErrorHandler;
import org.unreal.modelrouter.router.adapter.error.ErrorResponseBuilder;
import org.unreal.modelrouter.router.adapter.metrics.AdapterMetricsRecorder;
import org.unreal.modelrouter.router.adapter.retry.RetryPolicy;
import org.unreal.modelrouter.router.adapter.selector.InstanceSelector;
import org.unreal.modelrouter.router.adapter.support.AdapterContext;
import org.unreal.modelrouter.router.adapter.support.RequestProcessingSupport;
import org.unreal.modelrouter.router.adapter.support.ResilienceSupport;
import org.unreal.modelrouter.router.adapter.tracing.AdapterTracingManager;
import org.unreal.modelrouter.router.model.ModelRouterProperties;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import org.unreal.modelrouter.savings.governance.OutputBudgetPolicy;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * T1.2：S3b 输出预算在 BaseAdapter chat 入口的挂载测试。
 *
 * <p>验收③：用户显式 {@code max_tokens=8000} 不被 512 上限覆盖；
 * 验收④：开关关闭时请求体逐字段不变。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
class BaseAdapterOutputBudgetTest {

    @Mock private ModelServiceRegistry registry;
    @Mock private InstanceSelector instanceSelector;
    @Mock private RetryPolicy retryPolicy;
    @Mock private AdapterErrorHandler errorHandler;
    @Mock private AdapterMetricsRecorder metricsRecorder;
    @Mock private AdapterTracingManager tracingManager;
    @Mock private ErrorResponseBuilder errorResponseBuilder;
    @Mock private CapabilityChecker capabilityChecker;
    @Mock private TracingWebClientFactory tracingFactory;
    @Mock private WebClient webClient;
    @Mock private ServerHttpRequest httpRequest;
    @Mock private ObjectProvider<SavingsProperties> propertiesProvider;

    private MockedStatic<ApplicationContextProvider> acpMock;
    private TestAdapter adapter;
    private SavingsProperties properties;
    private ModelRouterProperties.ModelInstance instanceA;

    @BeforeEach
    void setUp() {
        instanceA = new ModelRouterProperties.ModelInstance();
        instanceA.setName("instA");
        instanceA.setBaseUrl("http://host-a:8080");
        instanceA.setPath("/v1/chat/completions");
        properties = new SavingsProperties();

        acpMock = mockStatic(ApplicationContextProvider.class);
        acpMock.when(() -> ApplicationContextProvider.getBean(TracingWebClientFactory.class))
                .thenReturn(tracingFactory);
        lenient().when(tracingFactory.createTracingWebClient(anyString())).thenReturn(webClient);
        lenient().when(httpRequest.getHeaders()).thenReturn(new HttpHeaders());

        AdapterContext context = new AdapterContext(registry, new ObjectMapper(), null);
        RequestProcessingSupport requestSupport = new RequestProcessingSupport(
                null, null, instanceSelector, null, null, null, null, null);
        ResilienceSupport resilienceSupport = new ResilienceSupport(
                capabilityChecker, errorHandler, retryPolicy, metricsRecorder,
                tracingManager, errorResponseBuilder);
        adapter = new TestAdapter(context, requestSupport, resilienceSupport);

        lenient().when(propertiesProvider.getIfAvailable()).thenReturn(properties);
        lenient().when(errorResponseBuilder.buildErrorResponse(any(Throwable.class)))
                .thenAnswer(inv -> Mono.error((Throwable) inv.getArgument(0)));

        ObjectProvider<org.unreal.modelrouter.savings.governance.OutputBudgetPolicy> policyProvider =
                mock(ObjectProvider.class);
        lenient().when(policyProvider.getIfAvailable()).thenReturn(new OutputBudgetPolicy(propertiesProvider));
        ReflectionTestUtils.setField(adapter, "outputBudgetPolicyProvider", policyProvider);
    }

    @AfterEach
    void tearDown() {
        acpMock.close();
    }

    private ChatDTO.Request chat(final Integer maxTokens) {
        return new ChatDTO.Request("gpt-x", List.of(new ChatDTO.Message("user", "hi", null)), false,
                maxTokens, 0.7, null, null, null, null, null, "u1", null);
    }

    private Mono<?> run(final ChatDTO.Request request) {
        when(instanceSelector.selectInstance(any(), anyString(), anyString())).thenReturn(instanceA);
        when(instanceSelector.getModelPath(any(), anyString())).thenReturn("/v1/chat/completions");
        return adapter.doProcessRequest(request, "Bearer t", httpRequest,
                ModelServiceRegistry.ServiceType.chat, "gpt-x",
                (req, auth, client, path, inst, st) -> Mono.just(ResponseEntity.ok("ok")));
    }

    @Test
    @DisplayName("验收③：显式 maxTokens=8000 时不被 512 上限覆盖")
    void explicitMaxTokensShouldNeverBeOverridden() {
        properties.setOutputMaxTokensByTaskEnabled(true);
        properties.setOutputMaxTokensByTask(Map.of("summarize", 512));
        httpRequest.getHeaders().add(OutputBudgetPolicy.TASK_TYPE_HEADER, "summarize");

        final ChatDTO.Request original = chat(8000);
        final ChatDTO.Request[] captured = new ChatDTO.Request[1];
        when(instanceSelector.selectInstance(any(), anyString(), anyString())).thenReturn(instanceA);
        when(instanceSelector.getModelPath(any(), anyString())).thenReturn("/v1/chat/completions");

        StepVerifier.create(adapter.doProcessRequest(original, "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "gpt-x",
                        (req, auth, client, path, inst, st) -> {
                            captured[0] = (ChatDTO.Request) req;
                            return Mono.just(ResponseEntity.ok("ok"));
                        }))
                .expectNextCount(1)
                .verifyComplete();

        assertSame(original, captured[0], "显式值场景应原对象透传（不重建）");
        assertEquals(8000, captured[0].maxTokens(), "验收③：显式 8000 永不被 512 覆盖");
    }

    @Test
    @DisplayName("maxTokens 未设置 + summarize 命中 → 注入 512 上限")
    void missingMaxTokensShouldInjectCap() {
        properties.setOutputMaxTokensByTaskEnabled(true);
        properties.setOutputMaxTokensByTask(Map.of("summarize", 512));
        httpRequest.getHeaders().add(OutputBudgetPolicy.TASK_TYPE_HEADER, "summarize");

        final ChatDTO.Request[] captured = new ChatDTO.Request[1];
        when(instanceSelector.selectInstance(any(), anyString(), anyString())).thenReturn(instanceA);
        when(instanceSelector.getModelPath(any(), anyString())).thenReturn("/v1/chat/completions");

        StepVerifier.create(adapter.doProcessRequest(chat(null), "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "gpt-x",
                        (req, auth, client, path, inst, st) -> {
                            captured[0] = (ChatDTO.Request) req;
                            return Mono.just(ResponseEntity.ok("ok"));
                        }))
                .expectNextCount(1)
                .verifyComplete();

        assertEquals(512, captured[0].maxTokens(), "未设置时应注入策略上限 512");
        assertEquals("gpt-x", captured[0].model(), "其余组件应逐字段原样保留");
        assertEquals("u1", captured[0].user());
        assertEquals(0.7, captured[0].temperature());
    }

    @Test
    @DisplayName("验收④：开关关闭时请求体逐字段不变")
    void disabledShouldKeepRequestUnchanged() {
        final ChatDTO.Request original = chat(null);
        final ChatDTO.Request[] captured = new ChatDTO.Request[1];
        when(instanceSelector.selectInstance(any(), anyString(), anyString())).thenReturn(instanceA);
        when(instanceSelector.getModelPath(any(), anyString())).thenReturn("/v1/chat/completions");

        StepVerifier.create(adapter.doProcessRequest(original, "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "gpt-x",
                        (req, auth, client, path, inst, st) -> {
                            captured[0] = (ChatDTO.Request) req;
                            return Mono.just(ResponseEntity.ok("ok"));
                        }))
                .expectNextCount(1)
                .verifyComplete();

        assertSame(original, captured[0], "开关关闭时不应重建请求对象");
        assertNull(captured[0].maxTokens(), "开关关闭时不得注入 maxTokens");
    }

    private static class TestAdapter extends BaseAdapter {
        TestAdapter(AdapterContext context, RequestProcessingSupport requestSupport,
                    ResilienceSupport resilienceSupport) {
            super(context, requestSupport, resilienceSupport);
        }

        @Override
        protected String getAdapterType() {
            return "test";
        }

        @Override
        public AdapterCapabilities supportCapability() {
            return AdapterCapabilities.builder().chat(true).build();
        }

        @SuppressWarnings("unchecked")
        Mono<?> doProcessRequest(Object request, String auth, ServerHttpRequest httpRequest,
                                 ModelServiceRegistry.ServiceType serviceType, String modelName,
                                 BaseAdapter.RequestProcessor<?> processor) {
            return processRequest(request, auth, httpRequest, serviceType, modelName,
                    (BaseAdapter.RequestProcessor<Object>) processor);
        }
    }
}
