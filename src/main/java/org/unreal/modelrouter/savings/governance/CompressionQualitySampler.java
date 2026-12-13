/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 压缩质量回归采样器（T4.8）——压缩后答案正确性抽检.
 *
 * <p>纯统计组件：给定"压缩前/后答案正确"两组样本，计算通过率差，供验收②
 * "压缩后通过率不低于基线 2 个百分点"判定。采样哪些请求由调用方按 samplingRate 决定，
 * 本类只做判定，不改写内容。</p>
 *
 * @author Trunkline Team
 */
@Component
public class CompressionQualitySampler {

    /** 默认允许的最大通过率下降（百分点）。 */
    public static final double DEFAULT_MAX_DROP_PERCENT = 2d;

    /** 采样判定结果：通过率均为百分数（0~100）。 */
    public record QualityCheck(boolean passed, double baselinePassRate, double compressedPassRate,
                               double dropPercent) {
    }

    /**
     * 质量回归判定（纯函数）.
     *
     * @param baselineCorrect   基线正确样本
     * @param compressedCorrect 压缩后正确样本
     * @param maxDropPercent    允许的最大通过率下降（百分点；&lt;=0 时用默认 2）
     * @return 判定
     */
    public static QualityCheck check(final List<Boolean> baselineCorrect,
                                     final List<Boolean> compressedCorrect,
                                     final double maxDropPercent) {
        final double base = passRate(baselineCorrect);
        final double comp = passRate(compressedCorrect);
        final double drop = base - comp;  // 正数表示下降
        final double tolerated = maxDropPercent > 0 ? maxDropPercent : DEFAULT_MAX_DROP_PERCENT;
        return new QualityCheck(drop <= tolerated, base, comp, drop);
    }

    private static double passRate(final List<Boolean> samples) {
        if (samples == null || samples.isEmpty()) {
            return 0d;
        }
        long correct = samples.stream().filter(v -> Boolean.TRUE.equals(v)).count();
        return (double) correct * 100d / samples.size();
    }
}
