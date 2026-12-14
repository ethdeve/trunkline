/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.billing.price.provider;

/**
 * S1/S5 能力下限上下文（T1/T2）：请求复杂度 + 任务类型。
 *
 * <p>放在 billing.price.provider 包——构造方 router.model.ModelServiceRegistry → 消费方
 * ProviderPriceWeighter 的依赖方向已存在，零新增依赖（v1.9 定位）。taskType 取请求头
 * X-Task-Type，complexityLevel 取 resolveS5Complexity（不含 taskType，须显式传入）。</p>
 *
 * @param complexityLevel high / mid / low / unknown
 * @param taskType        code / reasoning / analysis / 其它（null 时档位表按 reasoning 口径）
 * @author Trunkline Team
 */
public record CapabilityFloorContext(String complexityLevel, String taskType) {

    /** 开关关闭/无请求头时传空 Context（行为与改前逐元素一致）。 */
    public boolean isEmpty() {
        return complexityLevel == null || complexityLevel.isBlank();
    }
}
