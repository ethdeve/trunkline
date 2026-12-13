/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.billing.price.provider;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 渠道单价 SPI 的社区版兜底（T4.1）：恒 empty（无价表）。
 *
 * @author Trunkline Team
 */
public final class CommunityChannelPriceProvider implements ChannelPriceProvider {

    @Override
    public Optional<BigDecimal> resolve(final String model, final String provider) {
        return Optional.empty();
    }
}
