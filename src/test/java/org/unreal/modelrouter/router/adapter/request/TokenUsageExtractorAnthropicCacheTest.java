package org.unreal.modelrouter.router.adapter.request;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;
import org.unreal.modelrouter.monitor.service.TokenUsageRecorder;
import org.unreal.modelrouter.monitor.service.TokenUsageService;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * T1.4 S2：非流式用量提取的 Anthropic cache_read_input_tokens 归一回归。
 *
 * <p>验收③：{@code cacheHitTokens} 与厂商 usage 字段一致。Anthropic 的
 * {@code cache_read_input_tokens} 视为缓存命中；{@code cache_creation_input_tokens}
 * 是写缓存量（厂商按 input 价另计），不计命中。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("TokenUsageExtractor Anthropic 缓存命中提取（T1.4 验收③）")
class TokenUsageExtractorAnthropicCacheTest {

    private static final String ANTHROPIC_BODY =
            "{\"model\":\"claude-x\",\"usage\":{\"input_tokens\":1000,"
                    + "\"output_tokens\":50,"
                    + "\"cache_creation_input_tokens\":200,"
                    + "\"cache_read_input_tokens\":800}}";

    private static final String OPENAI_BODY =
            "{\"model\":\"gpt-4o\",\"usage\":{\"prompt_tokens\":900,"
                    + "\"completion_tokens\":60,\"total_tokens\":960,"
                    + "\"prompt_tokens_details\":{\"cached_tokens\":700}}}";

    @Mock
    private ApiKeyService apiKeyService;

    private final AtomicReference<TokenUsageRecordDTO> captured = new AtomicReference<>();

    private TokenUsageExtractor extractor;

    @BeforeEach
    void setUp() {
        final TokenUsageRecorder recorder = new TokenUsageRecorder(new TokenUsageService(null, null, null) {
            @Override
            public void recordTokenUsage(final TokenUsageRecordDTO record) {
                captured.set(record);
            }
        });
        extractor = new TokenUsageExtractor(
                new ObjectMapper(), recorder, apiKeyService, null, null, null);
    }

    @Test
    @DisplayName("Anthropic cache_read_input_tokens=800 → cacheHitTokens=800（creation 不计命中）")
    void anthropicCacheReadShouldMapToCacheHitTokens() {
        extractor.extractAndRecordTokenUsage(
                ANTHROPIC_BODY, "anthropic", "inst-1", null, null, null, null, "trace-a");

        final TokenUsageRecordDTO dto = captured.get();
        assertEquals(800L, dto.getCacheHitTokens(),
                "验收③：cacheHitTokens 必须与厂商 cache_read_input_tokens 一致");
        assertEquals(1000L, dto.getPromptTokens(), "input_tokens 归一 prompt 不受影响");
        assertEquals(50L, dto.getCompletionTokens(), "output_tokens 归一 completion 不受影响");
    }

    @Test
    @DisplayName("OpenAI prompt_tokens_details.cached_tokens 回归不受影响")
    void openAICachedTokensShouldStillMap() {
        extractor.extractAndRecordTokenUsage(
                OPENAI_BODY, "openai", "inst-1", null, null, null, null, "trace-b");

        assertEquals(700L, captured.get().getCacheHitTokens(),
                "OpenAI 形态既有提取口径不变");
    }
}
