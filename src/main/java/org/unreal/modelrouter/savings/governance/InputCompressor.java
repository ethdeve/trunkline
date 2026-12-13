/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.util.ArrayList;
import java.util.List;

/**
 * S6 输入压缩（T4.8）——多轮历史保留 system + 最近 N 轮 + 摘要.
 *
 * <p>只管输入侧（输出侧归 S3b）。压缩策略：system 消息全保留（纪律锚点，不改写），
 * 只保留最近 N 轮 user/assistant 消息，更早的历史折叠为一条 system 摘要占位
 * （真正的语义摘要由企业版/LLM 注入；OSS 侧产占位不编造内容）。压缩比例 0
 * （keepRecentTurns&lt;=0 且摘要关闭）时返回原消息列表（验收③恢复原样）。</p>
 *
 * <p>C 类 input-compression.enabled 默认 false，关闭时零动作。</p>
 *
 * @author Trunkline Team
 */
@Component
public class InputCompressor {

    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public InputCompressor(final SavingsConfigService configService,
                           final SavingsProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    /** 开关（C 类冷生效）。 */
    public boolean isEnabled() {
        return properties.isInputCompressionEnabled();
    }

    /**
     * 压缩消息列表（纯函数，不改入参）.
     *
     * @param messages 原消息
     * @param keepRecent 保留最近轮数（&lt;=0 时读 B 类配置）
     * @return 压缩后消息（保留 system + 最近 N 轮 + 折叠摘要占位）
     */
    public static List<ChatDTO.Message> compress(final List<ChatDTO.Message> messages,
                                                 final int keepRecent) {
        if (messages == null || messages.isEmpty()) {
            return messages;
        }
        final int keep = keepRecent > 0 ? keepRecent : 5;
        // 先收集 system 消息与其位置
        final List<ChatDTO.Message> system = new ArrayList<>();
        final List<ChatDTO.Message> conversational = new ArrayList<>();
        for (final ChatDTO.Message m : messages) {
            if (m != null && "system".equalsIgnoreCase(m.role())) {
                system.add(m);
            } else {
                conversational.add(m);
            }
        }
        if (conversational.size() <= keep) {
            return messages;  // 无需压缩
        }
        final List<ChatDTO.Message> result = new ArrayList<>(system);
        final int dropped = conversational.size() - keep;
        result.add(new ChatDTO.Message("system",
                "[已折叠 " + dropped + " 条历史消息；摘要由上级注入]", null));
        result.addAll(conversational.subList(conversational.size() - keep, conversational.size()));
        return result;
    }

    /** 带配置的压缩入口；开关关闭时原样返回。 */
    public List<ChatDTO.Message> apply(final List<ChatDTO.Message> messages) {
        if (!isEnabled()) {
            return messages;
        }
        final int keep = configService.getInt(SavingsConfigKeys.INPUT_COMPRESSION_KEEP_RECENT_TURNS.fullKey());
        return compress(messages, keep);
    }

    /** 压缩比（纯函数）：1 - 压缩后/原始 消息数（0=未压缩，越接近1压缩越狠）。 */
    public static double compressionRatio(final int original, final int compressed) {
        if (original <= 0) {
            return 0d;
        }
        return Math.max(0d, 1d - (double) compressed / original);
    }
}
