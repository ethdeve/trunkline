package org.unreal.modelrouter.savings;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * S2 Prompt 前缀稳定器（T1.4）。
 *
 * <p><b>职责边界（v1 检测型，不改写）</b>：厂商前缀缓存（OpenAI cached input /
 * Anthropic prompt caching）要求稳定 system 前缀——前缀里混入时间戳/随机 ID
 * 会让缓存断点失效、每次全额计费。本组件在转发前扫描 system 段，发现动态值
 * 模式时记 {@code PROMPT_PREFIX_DYNAMICS} 审计（只观测不拦截），供运营侧定位
 * "缓存永远不命中"的调用方。</p>
 *
 * <p><b>永不改写请求体</b>：{@link #stabilize} 恒返回原对象（验收①④：system
 * 前缀字节一致、开关 false 逐字节一致）；网关侧任何功能都不得向 system 段注入
 * 时间戳/随机 ID——本组件是该纪律的代码锚点与回归测试载体。厂商缓存标记
 * （Anthropic {@code cache_control} / OpenAI cached input）随透传自然保留，
 * {@link #hasVendorCacheControl} 供观测面识别。</p>
 *
 * <p><b>审计偏离</b>：{@code PROMPT_PREFIX_DYNAMICS} 不在 AuditEventType 31 项
 * 可落库枚举，复用可落库 {@code SYSTEM_MAINTENANCE} + action/details 标注
 * （同 C0/T1.1/T1.3 审计偏离策略）。同一请求只审一条，details 含命中模式摘要。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class PromptPrefixStabilizer {

    /** 前缀动态值审计动作标注（复用可落库 SYSTEM_MAINTENANCE 类型）。 */
    public static final String ACTION_PROMPT_PREFIX_DYNAMICS = "PROMPT_PREFIX_DYNAMICS";

    /** system 消息 role（OpenAI 形态；Anthropic system 由适配器转换层承载）。 */
    private static final String ROLE_SYSTEM = "system";

    /** ISO 时间戳 / 日期时间（2026-12-11T17:08:32 或 2026-12-11 17:08）。 */
    private static final Pattern ISO_TIMESTAMP =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}");

    /** Unix 毫秒时间戳（13 位数字，前后非数字）。 */
    private static final Pattern UNIX_MILLIS = Pattern.compile("(?<!\\d)1\\d{12}(?!\\d)");

    /** UUID v4 形态随机 ID。 */
    private static final Pattern UUID_RANDOM = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final SavingsProperties properties;
    private final ObjectProvider<SecurityAuditService> auditProvider;

    public PromptPrefixStabilizer(final SavingsProperties properties,
                                  final ObjectProvider<SecurityAuditService> auditProvider) {
        this.properties = properties;
        this.auditProvider = auditProvider;
    }

    /**
     * 转发前扫描 system 段。恒返回原对象（不改写）；开关开启且 system 段命中
     * 动态值模式时记审计（fire-and-forget，失败不影响请求链）。
     *
     * @param chat 原始请求
     * @return 恒为入参原对象
     */
    public ChatDTO.Request stabilize(final ChatDTO.Request chat) {
        if (!properties.isPromptCacheEnabled() || chat == null) {
            return chat;
        }
        try {
            final List<String> hits = scanSystemDynamics(chat);
            if (!hits.isEmpty()) {
                auditDynamics(chat.model(), hits);
            }
        } catch (final RuntimeException e) {
            log.debug("S2 前缀扫描失败（fail-open）: {}", e.toString());
        }
        return chat;
    }

    /**
     * 请求是否携带厂商缓存标记（Anthropic {@code cache_control} / OpenAI
     * {@code prompt_tokens_details} 由响应侧处理，此处只看请求侧 cache_control）。
     * 标记随透传自然保留，本方法仅作观测。
     */
    public boolean hasVendorCacheControl(final ChatDTO.Request chat) {
        return chat != null && scanCacheControl(chat);
    }

    /** 扫描 system 段动态值模式，返回命中的模式名列表（空=稳定前缀）。 */
    private List<String> scanSystemDynamics(final ChatDTO.Request chat) {
        final StringBuilder systemText = new StringBuilder();
        if (chat.messages() != null) {
            for (final ChatDTO.Message message : chat.messages()) {
                if (message != null && ROLE_SYSTEM.equals(message.role())) {
                    appendText(systemText, message.content());
                }
            }
        }
        final List<Map<String, Object>> wireMessages =
                chat.options() != null ? chat.options().getWireMessages() : null;
        if (wireMessages != null) {
            for (final Map<String, Object> message : wireMessages) {
                if (message != null && ROLE_SYSTEM.equals(String.valueOf(message.get("role")))) {
                    appendText(systemText, message.get("content"));
                }
            }
        }
        if (systemText.length() == 0) {
            return List.of();
        }
        final java.util.List<String> hits = new java.util.ArrayList<>();
        final String text = systemText.toString();
        if (ISO_TIMESTAMP.matcher(text).find()) {
            hits.add("iso-timestamp");
        }
        if (UNIX_MILLIS.matcher(text).find()) {
            hits.add("unix-millis");
        }
        if (UUID_RANDOM.matcher(text).find()) {
            hits.add("uuid-random-id");
        }
        return hits;
    }

    /** 深扫请求侧是否携带 cache_control 标记（messages / wireMessages 块）。 */
    private boolean scanCacheControl(final ChatDTO.Request chat) {
        if (chat.options() != null && chat.options().getWireMessages() != null) {
            for (final Map<String, Object> message : chat.options().getWireMessages()) {
                if (message != null && containsCacheControl(message)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 递归判定任意 JSON 值中是否含 cache_control 键（块结构位置随厂商而异）。 */
    private static boolean containsCacheControl(final Object value) {
        if (value instanceof Map<?, ?> map) {
            if (map.containsKey("cache_control")) {
                return true;
            }
            for (final Object child : map.values()) {
                if (containsCacheControl(child)) {
                    return true;
                }
            }
        } else if (value instanceof List<?> list) {
            for (final Object child : list) {
                if (containsCacheControl(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void appendText(final StringBuilder sb, final Object content) {
        if (content instanceof String text) {
            sb.append(text).append('\n');
        } else if (content != null) {
            sb.append(String.valueOf(content)).append('\n');
        }
    }

    private void auditDynamics(final String model, final List<String> hits) {
        try {
            final SecurityAuditService audit = auditProvider != null
                    ? auditProvider.getIfAvailable() : null;
            if (audit == null) {
                return;
            }
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(ACTION_PROMPT_PREFIX_DYNAMICS)
                    .resource("prompt-cache")
                    .details("PROMPT_PREFIX_DYNAMICS model=" + model
                            + ", patterns=" + hits
                            + "（system 前缀含动态值，厂商前缀缓存将无法命中，仅审计不拦截）")
                    .success(true)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> { },
                    e -> log.debug("PROMPT_PREFIX_DYNAMICS 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.debug("发送 PROMPT_PREFIX_DYNAMICS 审计异常: {}", e.toString());
        }
    }
}
