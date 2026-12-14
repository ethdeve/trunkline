/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.dto;

/**
 * S8 归因事实（同步段快照，随 DTO 透传到异步落库线程）.
 *
 * <p><b>线程纪律</b>：WebFlux 下请求属性只在同步段可读，异步落库线程读 ThreadLocal
 * 必丢且会串请求。本 record 由两个采集点（阻塞/流式）在同步段从请求属性派生后
 * 作为末参透传，落库侧只读快照，与 T0.1 {@code TaskAttributionContext} 同构。</p>
 *
 * @param originalModel 请求声明的逻辑模型（改写前），可为 null
 * @param routedModel   实际路由到的模型，可为 null
 * @param savingApplied 是否发生了节省动作（换模型/缓存命中/S5 改写）；null 表示未知、不写列
 * @param retryCount    本次调用的重试次数，0 表示无重试
 * @author Trunkline Team
 */
public record SavingAttributionFacts(String originalModel, String routedModel,
                                     Boolean savingApplied, int retryCount) {

    /** 无归因事实：旧重载与未装配采集点使用该实例，保持落库逐字段回归。 */
    public static final SavingAttributionFacts EMPTY =
            new SavingAttributionFacts(null, null, null, 0);
}
