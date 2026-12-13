package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.common.dto.ChatDTO;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T4.8 S6 输入压缩测试（验收①②③）.
 */
@DisplayName("T4.8 输入压缩测试")
class InputCompressorTest {

    private static ChatDTO.Message msg(final String role, final String text) {
        return new ChatDTO.Message(role, text, null);
    }

    @Test
    @DisplayName("验收①：多轮历史压缩，保留 system + 最近 N 轮 + 折叠摘要")
    void compressKeepsSystemAndRecent() {
        final List<ChatDTO.Message> messages = List.of(
                msg("system", "you are helpful"),
                msg("user", "q1"), msg("assistant", "a1"),
                msg("user", "q2"), msg("assistant", "a2"),
                msg("user", "q3"), msg("assistant", "a3"));
        final List<ChatDTO.Message> compressed = InputCompressor.compress(messages, 2);
        assertEquals(4, compressed.size(), "system + 摘要 + 最近2条 = 4");
        assertEquals("you are helpful", compressed.get(0).content());
        assertTrue(String.valueOf(compressed.get(1).content()).contains("折叠"));
        assertEquals("q3", compressed.get(2).content());
        assertEquals("a3", compressed.get(3).content());
        assertTrue(InputCompressor.compressionRatio(messages.size(), compressed.size()) > 0.2);
    }

    @Test
    @DisplayName("验收③：压缩比例 0（轮数足够）时原样返回")
    void noCompressionWhenWithinLimit() {
        final List<ChatDTO.Message> messages = List.of(msg("system", "s"), msg("user", "q"));
        assertEquals(messages, InputCompressor.compress(messages, 5));
        assertEquals(0d, InputCompressor.compressionRatio(10, 10));
    }

    private static List<Boolean> samples(final int correct, final int total) {
        final List<Boolean> list = new java.util.ArrayList<>();
        for (int i = 0; i < total; i++) {
            list.add(i < correct);
        }
        return list;
    }

    @Test
    @DisplayName("验收②：质量抽检通过率不低于基线 2 个百分点")
    void qualitySampler() {
        // 基线 90%，压缩后 92% → 通过（+2）
        final CompressionQualitySampler.QualityCheck ok =
                CompressionQualitySampler.check(samples(90, 100), samples(92, 100), 2);
        assertTrue(ok.passed());
        assertEquals(-2d, ok.dropPercent(), 0.01);
        // 压缩后 87% → 未通过（下降 3）
        final CompressionQualitySampler.QualityCheck bad =
                CompressionQualitySampler.check(samples(90, 100), samples(87, 100), 2);
        assertFalse(bad.passed());
    }

    @Test
    @DisplayName("null / 空消息原样返回")
    void nullAndEmpty() {
        assertEquals(null, InputCompressor.compress(null, 5));
        assertEquals(List.of(), InputCompressor.compress(List.of(), 5));
    }
}
