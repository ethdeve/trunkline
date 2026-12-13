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
import org.unreal.modelrouter.savings.governance.InFlightDedupRegistry;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * T1.3 G7 无效调用治理在 BaseAdapter chat 入口的挂载测试。
 *
 * <p>验收①：开关开启时两个并发同请求只产生 1 次下游（processor）调用；
 * 验收③：开关关闭时保持现状（各请求独立调用）；流式请求不参与在途合并。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
class BaseAdapterInFlightDedupTest {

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
        lenient().when(instanceSelector.selectInstance(any(), anyString(), anyString()))
                .thenReturn(instanceA);
        lenient().when(instanceSelector.getModelPath(any(), anyString()))
                .thenReturn("/v1/chat/completions");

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

        // 真注册表：不接 Redis / 审计（null provider → 仅本地合并路径）
        final ObjectProvider<InFlightDedupRegistry> registryProvider =
                mock(ObjectProvider.class);
        lenient().when(registryProvider.getIfAvailable())
                .thenReturn(new InFlightDedupRegistry(null, null));
        ReflectionTestUtils.setField(adapter, "inFlightDedupRegistryProvider", registryProvider);
        ReflectionTestUtils.setField(adapter, "savingsPropertiesProvider", propertiesProvider);
    }

    @AfterEach
    void tearDown() {
        acpMock.close();
    }

    private ChatDTO.Request chat(final boolean stream) {
        return new ChatDTO.Request("gpt-x", List.of(new ChatDTO.Message("user", "hi", null)),
                stream, null, 0.7, null, null, null, null, null, "u1", null);
    }

    @SuppressWarnings("unchecked")
    private BaseAdapter.RequestProcessor<Object> countingProcessor(final AtomicInteger calls,
            final java.time.Duration delay) {
        // 计数必须发生在订阅期（processor 在装配期即被调用构建链），用 Mono.defer 延迟
        return (req, auth, client, path, inst, st) -> Mono.defer(() -> {
            calls.incrementAndGet();
            return Mono.delay(delay).map(v -> ResponseEntity.ok("ok"));
        });
    }

    @SuppressWarnings("unchecked")
    private Mono<ResponseEntity<?>> dispatch(final ChatDTO.Request request,
            final BaseAdapter.RequestProcessor<Object> processor) {
        return adapter.doProcessRequest(request, "Bearer t", httpRequest,
                ModelServiceRegistry.ServiceType.chat, "gpt-x", processor);
    }

    @Test
    @DisplayName("验收①：开关开启，两个并发同请求只产生 1 次下游调用")
    void duplicateRequestsMergeIntoSingleDownstreamCall() {
        properties.setInflightDedupEnabled(true);
        properties.setDedupTtlSeconds(30);
        final AtomicInteger calls = new AtomicInteger();
        final BaseAdapter.RequestProcessor<Object> processor = countingProcessor(calls,
                Duration.ofMillis(150));

        final Mono<ResponseEntity<?>> first = dispatch(chat(false), processor);
        final Mono<ResponseEntity<?>> second = dispatch(chat(false), processor);

        final List<ResponseEntity<?>> results = Flux.merge(first, second)
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(2, results.size(), "两个请求都应拿到响应");
        assertEquals(1, calls.get(), "验收①：同请求并发应合并为 1 次下游调用");
    }

    @Test
    @DisplayName("验收③：开关关闭时各请求独立调用下游（现状回归）")
    void disabledSwitchKeepsIndependentCalls() {
        final AtomicInteger calls = new AtomicInteger();
        final BaseAdapter.RequestProcessor<Object> processor = countingProcessor(calls,
                Duration.ofMillis(50));

        final Mono<ResponseEntity<?>> first = dispatch(chat(false), processor);
        final Mono<ResponseEntity<?>> second = dispatch(chat(false), processor);

        final List<ResponseEntity<?>> results = Flux.merge(first, second)
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(2, results.size());
        assertEquals(2, calls.get(), "验收③：开关关闭时不应合并，保持 2 次独立调用");
    }

    @Test
    @DisplayName("流式请求不参与在途合并（一次性流不可重放）")
    void streamingRequestsBypassDedup() {
        properties.setInflightDedupEnabled(true);
        properties.setDedupTtlSeconds(30);
        final AtomicInteger calls = new AtomicInteger();
        final BaseAdapter.RequestProcessor<Object> processor = countingProcessor(calls,
                Duration.ofMillis(80));

        final Mono<ResponseEntity<?>> first = dispatch(chat(true), processor);
        final Mono<ResponseEntity<?>> second = dispatch(chat(true), processor);

        final List<ResponseEntity<?>> results = Flux.merge(first, second)
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(2, results.size());
        assertEquals(2, calls.get(), "流式请求应各自独立调用下游");
    }

    @Test
    @DisplayName("不同请求体不合并（哈希不同）")
    void differentBodiesExecuteIndependently() {
        properties.setInflightDedupEnabled(true);
        properties.setDedupTtlSeconds(30);
        final AtomicInteger calls = new AtomicInteger();
        final BaseAdapter.RequestProcessor<Object> processor = countingProcessor(calls,
                Duration.ofMillis(80));

        final ChatDTO.Request a = chat(false);
        final ChatDTO.Request b = new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("user", "different question", null)),
                false, null, 0.7, null, null, null, null, null, "u1", null);

        final List<ResponseEntity<?>> results = Flux.merge(
                        dispatch(a, processor), dispatch(b, processor))
                .collectList()
                .block(Duration.ofSeconds(5));

        assertEquals(2, results.size());
        assertEquals(2, calls.get(), "不同请求体不应互相合并");
    }

    @Test
    @DisplayName("开关开启但请求体哈希失败时 fail-open 放行")
    void hashFailureFailsOpen() {
        properties.setInflightDedupEnabled(true);
        // stop 组件含自引用对象 → Jackson 序列化抛异常 → 请求体哈希失败 → fail-open
        final java.util.Map<String, Object> evil = new java.util.HashMap<>();
        evil.put("self", evil);
        final ChatDTO.Request broken = new ChatDTO.Request("gpt-x",
                List.of(new ChatDTO.Message("user", "hi", null)),
                false, null, 0.7, null, null, null, null, evil, "u1", null);

        StepVerifier.create(dispatch(broken, countingProcessor(new AtomicInteger(),
                Duration.ofMillis(10))))
                .expectNextCount(1)
                .verifyComplete();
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
        Mono<ResponseEntity<?>> doProcessRequest(Object request, String auth,
                ServerHttpRequest httpRequest, ModelServiceRegistry.ServiceType serviceType,
                String modelName, BaseAdapter.RequestProcessor<?> processor) {
            return (Mono<ResponseEntity<?>>) processRequest(request, auth, httpRequest,
                    serviceType, modelName, (BaseAdapter.RequestProcessor<Object>) processor);
        }
    }
}
