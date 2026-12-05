package org.unreal.modelrouter.monitor.tracing.sampler;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P9-2：管理面写操作不受全局采样率影响。
 *
 * @author Trunkline Team
 */
@DisplayName("DelegatingSampler 控制台写操作强制采样")
class DelegatingSamplerConsoleWriteTest {

    private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";

    private final Sampler alwaysOff = Sampler.alwaysOff();
    private final DelegatingSampler sampler = new DelegatingSampler(() -> alwaysOff);

    @Test
    @DisplayName("登记过的写操作在采样率 0 下仍 RECORD_AND_SAMPLE")
    void knownConsoleWriteShouldBeRecordedAndSampled() {
        SamplingResult result = sampler.shouldSample(
            Context.root(), TRACE_ID, "config.instance.update", SpanKind.SERVER,
            Attributes.empty(), List.of());

        assertEquals(SamplingDecision.RECORD_AND_SAMPLE, result.getDecision());
    }

    @Test
    @DisplayName("读操作仍走当前采样策略")
    void readOperationShouldDelegateToCurrentSampler() {
        SamplingResult result = sampler.shouldSample(
            Context.root(), TRACE_ID, "GET /api/v1/models", SpanKind.SERVER,
            Attributes.empty(), List.of());

        assertEquals(SamplingDecision.DROP, result.getDecision());
    }

    @Test
    @DisplayName("delegate 为 null 时兜底全采")
    void nullDelegateShouldFallbackToAlwaysOn() {
        DelegatingSampler fallback = new DelegatingSampler(() -> null);
        SamplingResult result = fallback.shouldSample(
            Context.root(), TRACE_ID, "GET /health", SpanKind.SERVER,
            Attributes.empty(), List.of());

        assertEquals(SamplingDecision.RECORD_AND_SAMPLE, result.getDecision());
        assertEquals(Sampler.alwaysOn().getDescription(), fallback.getDescription());
    }
}
