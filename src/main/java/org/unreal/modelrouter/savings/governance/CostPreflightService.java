/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.quota.QuotaTokenEstimator;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.math.BigDecimal;

/**
 * H1 成本预估提示（T2.3）——转发前给出 token 消耗<b>区间</b>而非定值.
 *
 * <p>字符加权估算（{@link QuotaTokenEstimator}）只是启发式，精确分词随厂商/语言波动，
 * 因此绝不给定值：下界按输入估算乘 0.8（覆盖估算偏高），上界按估算乘 1.2 + max_tokens
 * （覆盖估算偏低 + 输出侧）。验收①要求 100 样本真实 token 落在区间内，留 20% 双向余量。</p>
 *
 * <p><b>纯提示不拦截</b>：本服务只算区间与是否越过确认阈值（B 类 cost-preflight.threshold-ratio），
 * 由前端决定是否弹确认框；开关为 C 类 cost-preflight.enabled（默认 false），关闭时零动作。
 * 只在超阈值时弹窗由前端处理，本服务提供 {@link #needsConfirmation(ChatDTO.Request, long)} 判定。</p>
 *
 * @author Trunkline Team
 */
@Component
public class CostPreflightService {

    /** 估算余量系数：下界 0.8、上界 1.2（覆盖分词器偏差）。 */
    private static final BigDecimal LOWER_FACTOR = new BigDecimal("0.8");
    private static final BigDecimal UPPER_FACTOR = new BigDecimal("1.2");

    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public CostPreflightService(final SavingsConfigService configService,
                                final SavingsProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    /**
     * 估算 token 区间（纯函数，可单测）.
     *
     * @param request chat 请求
     * @return [下界, 上界]，输入为 null 时返回 [0,0]
     */
    public static Range estimate(final ChatDTO.Request request) {
        if (request == null) {
            return new Range(0L, 0L);
        }
        final long prompt = QuotaTokenEstimator.estimate(request);
        final long lower = BigDecimal.valueOf(prompt).multiply(LOWER_FACTOR).longValue();
        long upper = BigDecimal.valueOf(prompt).multiply(UPPER_FACTOR).longValue() + 1L;
        if (request.maxTokens() != null) {
            upper += Math.max(0L, request.maxTokens());
        }
        return new Range(Math.max(0L, lower), Math.max(1L, upper));
    }

    /** 开关是否启用（C 类冷生效，直读 properties）。 */
    public boolean isEnabled() {
        return properties.isCostPreflightEnabled();
    }

    /**
     * 是否越过确认阈值：上界 / 单请求额度占比 ≥ threshold-ratio 时提示用户确认.
     *
     * <p>quotaLimit&lt;=0 时无法计算占比 → 返回 false（不弹窗，避免无意义确认）。</p>
     *
     * @param request    chat 请求
     * @param quotaLimit 剩余可用额度（token）；&lt;=0 视为未知
     * @return true 需弹确认
     */
    public boolean needsConfirmation(final ChatDTO.Request request, final long quotaLimit) {
        if (!isEnabled() || quotaLimit <= 0) {
            return false;
        }
        final double ratio = configService.getDouble(
                SavingsConfigKeys.COST_PREFLIGHT_THRESHOLD_RATIO.fullKey());
        final long upper = estimate(request).upper();
        return ratio > 0 && upper >= quotaLimit * ratio;
    }

    /** token 区间值对象。 */
    public record Range(long lower, long upper) {
    }
}
