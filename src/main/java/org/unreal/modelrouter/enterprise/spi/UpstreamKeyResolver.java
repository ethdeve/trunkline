/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.enterprise.spi;

import java.util.Optional;

/**
 * 上游真实 Key 解析器（G3 虚拟 Key 托管，T2.2）——企业版 KMS/Vault 接入点.
 *
 * <p>网关只持有虚拟 Key（SHA-256 哈希）与一个<b>引用</b>字符串
 * （{@code ApiKey.upstreamKeyRef}，形如 {@code kms://provider/alias/version}）。
 * 转发上游前，本 SPI 把引用解析成真实凭证明文；明文<b>仅在内存中瞬时存在</b>，
 * 不落配置库、不进日志与审计。</p>
 *
 * <p><b>社区版兜底</b>：{@link CommunityUpstreamKeyResolver} 恒返回 empty，
 * 即社区版不支持虚拟 Key（fail-closed：解析不出真实 Key 就不转发）。
 * 企业版注册 KMS 实现后随 {@code @ConditionalOnMissingBean} 自动退位。
 * 破坏性变更遵循 {@link EnterpriseSpiVersion} 版本纪律。</p>
 *
 * @author Trunkline Team
 */
public interface UpstreamKeyResolver {

    /**
     * 解析上游真实 Key 引用。
     *
     * @param keyRef 引用（{@code kms://...}），非空
     * @return 真实凭证明文；无法解析时 empty（调用方须 fail-closed）
     */
    Optional<String> resolve(String keyRef);
}
