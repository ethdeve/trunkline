package org.unreal.modelrouter.savings.governance;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.enterprise.config.TenantContextHolder;
import org.unreal.modelrouter.enterprise.spi.OutboundContentInspector;

import java.util.ArrayList;
import java.util.List;

/**
 * T1.5: 响应缓存命中路径的出站 DLP 复检钩子.
 *
 * <p>命中路径在 {@code ServiceRequestHandler.tryReadCachedResponse} 直接短路返回缓存值，
 * 不经过 BaseAdapter 的出站 DLP 检查链；规则热更新后旧缓存可能不再合规。本钩子在命中
 * 返回前复用既有 {@link OutboundContentInspector} SPI 扫一遍请求消息的文本内容，
 * <b>不新建 DLP 实现</b>（社区版 Noop 恒 ALLOW，零行为变化）。</p>
 *
 * <p>判定语义：{@code ALLOW} 放行命中；{@code BLOCK} / {@code SANITIZE} / null 判定 /
 * 实现抛异常一律放弃命中返回 {@code false}，由调用方走正常链——正常链会按主线语义
 * 二次检查并完成阻断或脱敏，避免命中路径与主线判定分叉。非 chat DTO（embedding/rerank）
 * 与 inspector 未装配时直接放行（SPI 仅支持 chat 消息检查）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class CacheHitDlpGuard {

    /** 既有出站 DLP SPI（可选注入；未装配时整段跳过）。 */
    @Autowired(required = false)
    private OutboundContentInspector outboundContentInspector;

    /**
     * 缓存命中是否允许直接返回.
     *
     * @param model     模型名（用于审计标签与 SPI 输入）
     * @param requestDto 原始请求 DTO（仅 chat 参与扫描）
     * @return true 放行命中；false 放弃命中走正常链
     */
    public boolean allowsCachedResponse(final String model, final Object requestDto) {
        if (!(requestDto instanceof ChatDTO.Request chat) || outboundContentInspector == null) {
            return true;
        }
        final List<String> texts = new ArrayList<>();
        if (chat.messages() != null) {
            for (final ChatDTO.Message message : chat.messages()) {
                texts.add(message == null ? null : message.content());
            }
        }
        try {
            final OutboundContentInspector.InspectionDecision decision =
                    outboundContentInspector.inspect(new OutboundContentInspector.InspectionInput(
                            model, texts, chat.user(), TenantContextHolder.currentTenantId()));
            return decision != null && decision.verdict() == OutboundContentInspector.Verdict.ALLOW;
        } catch (Exception e) {
            // fail-closed：实现异常时不放行命中，正常链会按主线语义拒绝
            return false;
        }
    }
}
