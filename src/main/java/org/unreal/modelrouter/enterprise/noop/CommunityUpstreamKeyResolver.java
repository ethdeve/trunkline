/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.enterprise.noop;

import org.unreal.modelrouter.enterprise.spi.UpstreamKeyResolver;

import java.util.Optional;

/**
 * 上游真实 Key 解析器的社区版兜底（T2.2）：恒返回 empty（fail-closed）。
 *
 * <p>社区版无 KMS/Vault，虚拟 Key 引用无法解析 → 调用方据此拒绝转发，
 * 不静默降级成明文 Key。企业版注册实现后本类随 {@code @ConditionalOnMissingBean} 退位。</p>
 *
 * @author Trunkline Team
 */
public final class CommunityUpstreamKeyResolver implements UpstreamKeyResolver {

    @Override
    public Optional<String> resolve(final String keyRef) {
        return Optional.empty();
    }
}
