package org.unreal.modelrouter.router.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.unreal.modelrouter.router.adapter.processor.StreamingRequestProcessor;
import org.unreal.modelrouter.router.adapter.support.AdapterContext;
import org.unreal.modelrouter.router.adapter.support.RequestProcessingSupport;
import org.unreal.modelrouter.router.adapter.support.ResilienceSupport;
import org.unreal.modelrouter.router.adapter.transformer.ResponseTransformer;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import reactor.core.publisher.Mono;

import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/**
 * P18-a 源码接线守卫（上游 StreamChunkWiringGuardTest 同题）。
 *
 * <p>病根回归：BaseAdapter.processStreamingRequest 原调用 8 参重载，
 * transformChunkFn 恒传 null → 子类 transformStreamChunk <b>从未被调用</b>。
 * 本守卫以行为断言锁定：流式链路必须把子类块转换器传给 StreamingRequestProcessor，
 * 且捕获到的函数确实委托子类实现。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("P18-a: BaseAdapter 流式分块转换器接线守卫")
class StreamChunkWiringGuardTest {

    @Mock
    private AdapterContext context;

    @Mock
    private RequestProcessingSupport requestSupport;

    @Mock
    private ResilienceSupport resilienceSupport;

    @Mock
    private ResponseTransformer responseTransformer;

    @Mock
    private StreamingRequestProcessor streamingProcessor;

    private WiringProbeAdapter adapter;

    @BeforeEach
    void setUp() {
        lenient().when(context.getObjectMapper()).thenReturn(new ObjectMapper());
        lenient().when(requestSupport.getResponseTransformer()).thenReturn(responseTransformer);
        lenient().when(requestSupport.getStreamingProcessor()).thenReturn(streamingProcessor);
        lenient().when(responseTransformer.adaptModelName(anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(responseTransformer.transformRequest(any(), anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        adapter = new WiringProbeAdapter(context, requestSupport, resilienceSupport);
    }

    @Test
    @DisplayName("processStreamingRequest 必须传子类 transformStreamChunk（修复前恒 null）")
    void baseAdapterMustWireSubclassChunkTransformer() {
        final Object request = new Object();
        lenient().when(streamingProcessor.processStreamingRequest(
                        any(), any(), any(), any(), any(), any(), anyString(), any(), any()))
                .thenAnswer(inv -> Mono.just(ResponseEntity.ok().build()));

        adapter.call(request, "Bearer test", "/v1/chat/completions", null);

        @SuppressWarnings("unchecked")
        final ArgumentCaptor<Function<String, String>> captor =
                ArgumentCaptor.forClass((Class<Function<String, String>>) (Class<?>) Function.class);
        verify(streamingProcessor).processStreamingRequest(
                same(request), eq("Bearer test"), isNull(), eq("/v1/chat/completions"),
                isNull(), eq(ModelServiceRegistry.ServiceType.chat), eq("probe"),
                captor.capture(), isNull());

        final Function<String, String> wired = captor.getValue();
        assertNotNull(wired, "transformChunkFn 不得为 null——否则子类块转换器永不生效");
        assertEquals("probe:chunk", wired.apply("chunk"),
                "捕获到的转换函数必须委托子类 transformStreamChunk 实现");
    }

    /** 最小子类：仅覆盖接线相关方法，暴露 protected 入口 */
    private static final class WiringProbeAdapter extends BaseAdapter {
        WiringProbeAdapter(final AdapterContext context,
                           final RequestProcessingSupport requestSupport,
                           final ResilienceSupport resilienceSupport) {
            super(context, requestSupport, resilienceSupport);
        }

        @Override
        public AdapterCapabilities supportCapability() {
            return null;
        }

        @Override
        protected String getAdapterType() {
            return "probe";
        }

        @Override
        protected String transformStreamChunk(final String chunk) {
            return "probe:" + chunk;
        }

        Mono<? extends ResponseEntity<?>> call(final Object request, final String authorization,
                                                final String path, final ServerHttpRequest httpRequest) {
            return processStreamingRequest(request, authorization, null, path,
                    null, ModelServiceRegistry.ServiceType.chat, httpRequest);
        }
    }
}
