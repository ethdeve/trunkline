/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.util.Map;

/**
 * H8 降级透明通知（T4.7）——每次降档产出完整四字段 trace + 人读文案.
 *
 * <p>四字段（方案验收①）：{@code logicalModel}（请求的逻辑模型）、{@code resolvedModel}
 * （实际解析模型）、{@code routeReason}（来自 S4/S5 的 trace 原因）、{@code fallback}
 * （是否降级链命中）。无降档（logical==resolved 且 !fallback）时不产通知（验收③）。</p>
 *
 * <p>文案含恢复路径（验收②）：提示用户可显式指定模型/关闭语义路由来恢复。C 类
 * {@code downgrade-notice.enabled} 默认 false，关闭时 {@link #notice} 返回 empty（trace 仍可
 * 由调用方独立记录，本类只管"向人呈现"的载体）。</p>
 *
 * @author Trunkline Team
 */
@Component
public class DowngradeNoticeService {

    private final SavingsProperties properties;

    public DowngradeNoticeService(final SavingsProperties properties) {
        this.properties = properties;
    }

    /** 降档通知载体。 */
    public record Notice(String logicalModel, String resolvedModel, String routeReason,
                         boolean fallback, String message) {
        /** 四字段 trace（可落 span attributes）。 */
        public Map<String, Object> trace() {
            return Map.of(
                    "logicalModel", logicalModel == null ? "" : logicalModel,
                    "resolvedModel", resolvedModel == null ? "" : resolvedModel,
                    "routeReason", routeReason == null ? "" : routeReason,
                    "fallback", fallback);
        }
    }

    /** 是否发生降档（纯函数）。 */
    public static boolean isDowngrade(final String logical, final String resolved, final boolean fallback) {
        if (logical == null || resolved == null) {
            return false;
        }
        return fallback || !logical.equals(resolved);
    }

    /** 构造通知；开关关闭或无降档时 empty。 */
    public java.util.Optional<Notice> notice(final String logical, final String resolved,
                                             final String routeReason, final boolean fallback) {
        if (!properties.isDowngradeNoticeEnabled() || !isDowngrade(logical, resolved, fallback)) {
            return java.util.Optional.empty();
        }
        final String message = String.format(
                "已从 %s 降档到 %s（原因：%s）。质量可能受影响；如需恢复，请显式指定模型或关闭自动语义路由。",
                logical, resolved, routeReason == null ? "未知" : routeReason);
        return java.util.Optional.of(new Notice(logical, resolved, routeReason, fallback, message));
    }
}
