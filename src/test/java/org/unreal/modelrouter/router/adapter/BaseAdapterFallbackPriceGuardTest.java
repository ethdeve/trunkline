package org.unreal.modelrouter.router.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.util.ApplicationContextProvider;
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
import org.unreal.modelrouter.savings.guard.FallbackPriceGuard;
import org.unreal.modelrouter.savings.guard.GuardVerdict;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.net.ConnectException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * T1.1：S0 价格守卫在 BaseAdapter 重试决策点的挂载测试。
 *
 * <p>验收：① 守卫拒绝时 processor 只调 1 次（重试=0）；② 拒绝记 FALLBACK_BLOCKED 审计；
 * ③ 守卫放行时故障转移链路（failedKeys + 重选）不被破坏；④ 守卫缺失/异常 fail-open 逐跳放行。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
class BaseAdapterFallbackPriceGuardTest {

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
    @Mock private FallbackPriceGuard priceGuard;
    @Mock private SecurityAuditService auditService;
    @Mock private ObjectProvider<FallbackPriceGuard> guardProvider;
    @Mock private ObjectProvider<SecurityAuditService> auditProvider;

    private MockedStatic<ApplicationContextProvider> acpMock;
    private TestAdapter adapter;
    private ModelRouterProperties.ModelInstance instanceA;
    private ModelRouterProperties.ModelInstance instanceB;

    @BeforeEach
    void setUp() {
        instanceA = instance("instA");
        instanceB = instance("instB");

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

        lenient().when(errorHandler.classifyError(any())).thenReturn("503");
        lenient().when(retryPolicy.calculateRetryDelay(anyInt())).thenReturn(0L);
        lenient().when(errorResponseBuilder.buildErrorResponse(any(Throwable.class)))
                .thenAnswer(inv -> Mono.error((Throwable) inv.getArgument(0)));
        lenient().when(auditService.recordEvent(any())).thenReturn(Mono.empty());

        // 默认装配守卫与审计 provider（各用例可覆盖）
        lenient().when(guardProvider.getIfAvailable()).thenReturn(priceGuard);
        lenient().when(auditProvider.getIfAvailable()).thenReturn(auditService);
        ReflectionTestUtils.setField(adapter, "fallbackPriceGuardProvider", guardProvider);
        ReflectionTestUtils.setField(adapter, "auditServiceProvider", auditProvider);
    }

    @AfterEach
    void tearDown() {
        acpMock.close();
    }

    /** 守卫拒绝：processor 只调 1 次，无重试、无重选、审计 FALLBACK_BLOCKED。 */
    @Test
    void guardDeniedShouldStopRetryAndAudit() {
        commonRetryStubs();
        when(priceGuard.check(anyString(), anyInt())).thenReturn(GuardVerdict.deny("ATTEMPT_LIMIT: test"));

        AtomicInteger calls = new AtomicInteger();
        BaseAdapter.RequestProcessor<Object> processor = (req, auth, client, path, inst, st) -> {
            calls.incrementAndGet();
            return Mono.error(new ConnectException("down"));
        };

        StepVerifier.create(adapter.doProcessRequest(new Object(), "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "m", processor))
                .expectError(ConnectException.class)
                .verify();

        assertEquals(1, calls.get(), "守卫拒绝后 processor 只应调用 1 次（重试=0）");
        verify(registry, never()).selectInstance(any(), anyString(), isNull()); // 未重选实例
        verify(tracingManager, never()).recordRetry(anyString(), any(), anyInt(), anyInt(), any());
        verify(auditService).recordEvent(argThat(event ->
                "FALLBACK_BLOCKED".equals(event.getAction())
                        && event.getDetails() != null
                        && event.getDetails().contains("FALLBACK_BLOCKED")));
    }

    /** 守卫放行：故障转移链路正常（重选 B），审计不触发。 */
    @Test
    void guardAllowedShouldKeepFailoverIntact() {
        commonRetryStubs();
        when(priceGuard.check(anyString(), anyInt())).thenReturn(GuardVerdict.allow());
        when(registry.selectInstance(any(), anyString(), isNull())).thenReturn(instanceB);

        AtomicInteger calls = new AtomicInteger();
        BaseAdapter.RequestProcessor<Object> processor = (req, auth, client, path, inst, st) -> {
            if (calls.incrementAndGet() == 1) {
                return Mono.error(new ConnectException("A down"));
            }
            return Mono.just(ResponseEntity.ok("ok"));
        };

        StepVerifier.create(adapter.doProcessRequest(new Object(), "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "m", processor))
                .expectNextCount(1)
                .verifyComplete();

        assertEquals(2, calls.get(), "守卫放行时故障转移应重试到实例 B");
        verify(auditService, never()).recordEvent(any());
    }

    /** 守卫 bean 缺失：fail-open 逐跳放行，不改变主链路。 */
    @Test
    void guardMissingShouldFailOpen() {
        commonRetryStubs();
        when(guardProvider.getIfAvailable()).thenReturn(null);
        when(registry.selectInstance(any(), anyString(), isNull())).thenReturn(instanceB);

        AtomicInteger calls = new AtomicInteger();
        BaseAdapter.RequestProcessor<Object> processor = (req, auth, client, path, inst, st) -> {
            if (calls.incrementAndGet() == 1) {
                return Mono.error(new ConnectException("A down"));
            }
            return Mono.just(ResponseEntity.ok("ok"));
        };

        StepVerifier.create(adapter.doProcessRequest(new Object(), "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "m", processor))
                .expectNextCount(1)
                .verifyComplete();
        assertEquals(2, calls.get(), "守卫缺失时应逐跳放行（原有重试行为不变）");
    }

    /** 守卫判定异常：fail-open 放行，不影响重试。 */
    @Test
    void guardExceptionShouldFailOpen() {
        commonRetryStubs();
        when(priceGuard.check(anyString(), anyInt())).thenThrow(new IllegalStateException("guard boom"));
        when(registry.selectInstance(any(), anyString(), isNull())).thenReturn(instanceB);

        AtomicInteger calls = new AtomicInteger();
        BaseAdapter.RequestProcessor<Object> processor = (req, auth, client, path, inst, st) -> {
            if (calls.incrementAndGet() == 1) {
                return Mono.error(new ConnectException("A down"));
            }
            return Mono.just(ResponseEntity.ok("ok"));
        };

        StepVerifier.create(adapter.doProcessRequest(new Object(), "Bearer t", httpRequest,
                        ModelServiceRegistry.ServiceType.chat, "m", processor))
                .expectNextCount(1)
                .verifyComplete();
        assertEquals(2, calls.get(), "守卫判定异常时应 fail-open 放行重试");
    }

    private void commonRetryStubs() {
        when(instanceSelector.selectInstance(any(), anyString(), anyString())).thenReturn(instanceA);
        when(instanceSelector.getModelPath(any(), anyString())).thenReturn("/v1/chat/completions");
        when(retryPolicy.canRetry(eq(0), any(), anyInt())).thenReturn(true);
        when(retryPolicy.isRetryable(any(ConnectException.class))).thenReturn(true);
    }

    private static ModelRouterProperties.ModelInstance instance(final String name) {
        ModelRouterProperties.ModelInstance inst = new ModelRouterProperties.ModelInstance();
        inst.setName(name);
        inst.setBaseUrl("http://" + name + ":8080");
        inst.setPath("/v1/chat/completions");
        return inst;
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
