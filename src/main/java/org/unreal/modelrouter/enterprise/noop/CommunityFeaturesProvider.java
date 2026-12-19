/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.enterprise.noop;

import org.unreal.modelrouter.enterprise.spi.EnterpriseFeaturesProvider;

import java.util.Map;

/**
 * 社区版企业能力兜底（O6）：只暴露社区已有的基础能力，企业能力位恒缺。
 *
 * <p>V21 基础价下沉后返回 {@code {edition=community, basicPricing=true}}：
 * {@code basicPricing} 仅解锁价表页（OSS 已有 {@code /api/config/prices}），
 * 不触碰多页共用的企业 {@code billing} 总开关（R17），企业 UI 仍全部按「升级企业版」渲染。
 * <b>{@code edition=community} 必须同键返回</b>（R26）：前端以它判定 features 加载完成，
 * 缺键会导致 {@code ensureLoaded()} 每次重发请求、缓存永不生效。</p>
 *
 * <p>商业版 jar 在场时本类随 {@code @ConditionalOnMissingBean} 退位，
 * 企业版 features 由企业仓实现，前端 OR 判据 {@code billing || basicPricing} 保证行为逐字不变。</p>
 *
 * @author Trunkline Team
 */
public class CommunityFeaturesProvider implements EnterpriseFeaturesProvider {

    /** 社区能力集（不可变，共享实例防每请求重建）。 */
    private static final Map<String, Object> COMMUNITY_FEATURES = Map.of(
            "edition", "community", "basicPricing", true);

    @Override
    public Map<String, Object> getFeatures() {
        return COMMUNITY_FEATURES;
    }
}
