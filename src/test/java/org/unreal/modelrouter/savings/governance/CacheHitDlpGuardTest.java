package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.common.dto.EmbeddingDTO;
import org.unreal.modelrouter.enterprise.spi.OutboundContentInspector;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T1.5: 缓存命中路径出站 DLP 复检测试（验收③：命中时扫描恰好一次）.
 */
@DisplayName("T1.5 缓存命中 DLP 复检测试")
@ExtendWith(MockitoExtension.class)
class CacheHitDlpGuardTest {

    @Mock
    private OutboundContentInspector inspector;

    @InjectMocks
    private CacheHitDlpGuard guard;

    @Test
    @DisplayName("ALLOW 放行命中，且扫描恰好一次")
    void allowPassesHitWithOneScan() {
        when(inspector.inspect(any())).thenReturn(OutboundContentInspector.InspectionDecision.allow());

        assertTrue(guard.allowsCachedResponse("gpt-4", chat("secret text")));
        verify(inspector, times(1)).inspect(any());
    }

    @Test
    @DisplayName("BLOCK 放弃命中走正常链")
    void blockBypassesHit() {
        when(inspector.inspect(any())).thenReturn(
                OutboundContentInspector.InspectionDecision.block("rule-1", "命中敏感数据"));

        assertFalse(guard.allowsCachedResponse("gpt-4", chat("secret text")));
    }

    @Test
    @DisplayName("SANITIZE 也放弃命中（由正常链执行脱敏，避免判定分叉）")
    void sanitizeBypassesHit() {
        when(inspector.inspect(any())).thenReturn(
                OutboundContentInspector.InspectionDecision.sanitize(List.of("***"), "rule-2", "脱敏"));

        assertFalse(guard.allowsCachedResponse("gpt-4", chat("secret text")));
    }

    @Test
    @DisplayName("null 判定 fail-closed 放弃命中")
    void nullDecisionBypassesHit() {
        when(inspector.inspect(any())).thenReturn(null);
        assertFalse(guard.allowsCachedResponse("gpt-4", chat("text")));
    }

    @Test
    @DisplayName("SPI 抛异常 fail-closed 放弃命中")
    void exceptionBypassesHit() {
        when(inspector.inspect(any())).thenThrow(new IllegalStateException("engine down"));
        assertFalse(guard.allowsCachedResponse("gpt-4", chat("text")));
    }

    @Test
    @DisplayName("非 chat DTO 不扫（embedding/rerank 缓存命中零动作）")
    void nonChatSkipsScan() {
        assertTrue(guard.allowsCachedResponse("embed",
                new EmbeddingDTO.Request("embed-model", "text", null, null, null, null)));
        verify(inspector, never()).inspect(any());
    }

    private static ChatDTO.Request chat(final String content) {
        return new ChatDTO.Request("gpt-4",
                List.of(new ChatDTO.Message("user", content, null)),
                false, null, 0.0d, null, null, null, null, null, "u1", null);
    }
}
