package org.unreal.modelrouter.router.adapter.processor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.router.adapter.transformer.ResponseTransformer;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T1.4 S2：流式 Anthropic 原生事件 {@code message_start} 的缓存命中提取回归。
 *
 * <p>验收③：{@code cacheHitTokens} 与厂商 usage 字段一致——Anthropic 流式在
 * {@code message_start.message.usage.cache_read_input_tokens} 给出命中量。</p>
 *
 * @author Trunkline Team
 */
class StreamingAnthropicCacheExtractionTest {

    private StreamingRequestProcessor processor;

    @BeforeEach
    void setUp() {
        final ResponseTransformer transformer = mock(ResponseTransformer.class);
        when(transformer.transformStreamChunk(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> inv.getArgument(0));
        processor = new StreamingRequestProcessor(transformer);
    }

    private void invokeExtract(final String chunk,
                               final AtomicLong promptTokens,
                               final AtomicLong completionTokens,
                               final AtomicLong totalTokens,
                               final AtomicLong cacheHitTokens,
                               final AtomicLong cacheMissTokens,
                               final StringBuilder contentBuilder,
                               final AtomicReference<String> modelRef) throws Exception {
        final var method = StreamingRequestProcessor.class.getDeclaredMethod("extractUsageAndContent",
                String.class, AtomicLong.class, AtomicLong.class, AtomicLong.class,
                AtomicLong.class, AtomicLong.class,
                StringBuilder.class, AtomicReference.class);
        method.setAccessible(true);
        method.invoke(processor, chunk, promptTokens, completionTokens, totalTokens,
                cacheHitTokens, cacheMissTokens, contentBuilder, modelRef);
    }

    @Test
    @DisplayName("message_start 携带 cache_read_input_tokens=800 → cacheHitTokens=800")
    void messageStartCacheReadShouldMapToCacheHit() throws Exception {
        final AtomicLong promptTokens = new AtomicLong(0);
        final AtomicLong completionTokens = new AtomicLong(0);
        final AtomicLong totalTokens = new AtomicLong(0);
        final AtomicLong cacheHitTokens = new AtomicLong(0);
        final AtomicLong cacheMissTokens = new AtomicLong(0);
        final StringBuilder contentBuilder = new StringBuilder();
        final AtomicReference<String> modelRef = new AtomicReference<>("unknown");

        final String chunk = "{\"type\":\"message_start\",\"message\":{\"model\":\"claude-x\","
                + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":5,"
                + "\"cache_creation_input_tokens\":200,\"cache_read_input_tokens\":800}}}";

        invokeExtract(chunk, promptTokens, completionTokens, totalTokens,
                cacheHitTokens, cacheMissTokens, contentBuilder, modelRef);

        assertEquals(800L, cacheHitTokens.get(),
                "验收③：流式 cacheHitTokens 必须与 cache_read_input_tokens 一致");
        assertEquals(1000L, promptTokens.get());
        assertEquals("claude-x", modelRef.get());
    }

    @Test
    @DisplayName("无 cache 字段的 OpenAI 形态回归不受影响")
    void openAiShapeWithoutCacheStillWorks() throws Exception {
        final AtomicLong promptTokens = new AtomicLong(0);
        final AtomicLong completionTokens = new AtomicLong(0);
        final AtomicLong totalTokens = new AtomicLong(0);
        final AtomicLong cacheHitTokens = new AtomicLong(0);
        final AtomicLong cacheMissTokens = new AtomicLong(0);
        final StringBuilder contentBuilder = new StringBuilder();
        final AtomicReference<String> modelRef = new AtomicReference<>("unknown");

        final String chunk = "{\"model\":\"gpt-4\",\"choices\":[{\"delta\":{\"content\":\"hello\"}}],"
                + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":20,\"total_tokens\":30}}";

        invokeExtract(chunk, promptTokens, completionTokens, totalTokens,
                cacheHitTokens, cacheMissTokens, contentBuilder, modelRef);

        assertEquals(0L, cacheHitTokens.get());
        assertTrue(contentBuilder.toString().contains("hello"), "正文累积不受影响");
    }
}
