/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

/**
 * G4 异常流量检测信号（T2.1）.
 *
 * <p>{@code dimension} 为检测维度（TOKEN / COST），{@code pattern} 为三不对称模式
 * （FREQUENCY 频率 / PATTERN 模式 / OWNERSHIP 归属），{@code windowSeconds} 为
 * 判定窗口，{@code observed} / {@code threshold} 为观测值与阈值，
 * {@code anomaly} 表示是否越过阈值。</p>
 *
 * <p>纯值对象，不含行为；{@link AnomalyDetector} 产出、{@link AnomalyActionRouter} 消费。</p>
 *
 * @author Trunkline Team
 */
public record AnomalySignal(
        Dimension dimension,
        Pattern pattern,
        long windowSeconds,
        long observed,
        long threshold,
        boolean anomaly) {

    /** 检测维度（按 token / 费用计数，非 QPS）。 */
    public enum Dimension {
        TOKEN,
        COST
    }

    /** 三不对称模式。 */
    public enum Pattern {
        /** 频率不对称：短窗内 token/费用突增。 */
        FREQUENCY,
        /** 模式不对称：同一请求体反复出现（与 G7 环路相邻，但按 token/费用累计）。 */
        PATTERN,
        /** 归属不对称：单一归属方占比过高。 */
        OWNERSHIP
    }
}
