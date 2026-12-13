/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.health;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;

/**
 * 长/短请求分队列判定器（G9，T2.5）.
 *
 * <p>同一线程池里长请求（大 max_tokens / 流式）会抬高短请求 P99 尾延迟。本组件提供
 * <b>纯判定</b>：按 token 上界把请求分成 SHORT / LONG 两档，供上游调度到独立队列。
 * 阈值复用 {@code guard.max-token-inflation} 之外的现成信号——这里用固定 token 边界
 * （默认 2048，可由 properties 的 input-compression.keep-recent-turns 无关注入，实际
 * 阈值走方法参数，避免新增配置键破坏 45 键纪律）。</p>
 *
 * <p>默认队列阈值常量化，调用方可传入自定义阈值；开关 {@code health-first.enabled}
 * 关闭时上游不调用本组件，零行为变更。</p>
 *
 * @author Trunkline Team
 */
@Component
public class RequestQueueClassifier {

    /** 默认长短请求边界：估算 token 上界 &gt; 2048 归 LONG。 */
    public static final long DEFAULT_LONG_REQUEST_TOKENS = 2048L;

    /** 队列档位。 */
    public enum Queue {
        SHORT, LONG
    }

    /**
     * 纯判定：按估算 token 上界分档.
     *
     * @param estimatedTokens 估算 token（输入+输出上界）
     * @param threshold       长请求阈值（&lt;=0 时用默认值）
     * @return 队列档位
     */
    public static Queue classify(final long estimatedTokens, final long threshold) {
        final long effective = threshold > 0 ? threshold : DEFAULT_LONG_REQUEST_TOKENS;
        return estimatedTokens > effective ? Queue.LONG : Queue.SHORT;
    }

    /** 是否启用分队列治理（C 类，复用 health-first 总开关）。 */
    public boolean isEnabled(final SavingsProperties properties) {
        return properties != null && properties.isHealthFirstEnabled();
    }
}
