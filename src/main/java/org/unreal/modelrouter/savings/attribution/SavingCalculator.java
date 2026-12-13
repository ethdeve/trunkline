/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.attribution;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 省钱金额计算器 SPI（T4.10）——企业版按价表/财务口径实现.
 *
 * <p>社区版无价，默认实现恒 empty（金额列标"待定价"）。破坏性变更遵循
 * {@code EnterpriseSpiVersion} 纪律；本 SPI 只读快照，不改账本。</p>
 *
 * @author Trunkline Team
 */
public interface SavingCalculator {
    /** 计算本次节省金额（¥）；无价/口径不足时 empty。 */
    Optional<BigDecimal> compute(UsageSnapshot snapshot);
}
