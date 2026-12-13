package org.unreal.modelrouter.savings.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.ChatDTO;
import org.unreal.modelrouter.config.core.SavingsProperties;

/**
 * S3b 结构化输出出站校验（T1.2）。
 *
 * <p>请求携带 {@code structuredOutputs}（JSON schema）且开关
 * {@code output.schema-validation.enabled} 开启时，对<b>非流式</b>响应 body 做
 * 合法 JSON 可解析性校验；不符合时记 {@code SCHEMA_MISMATCH} 审计，让"格式错 →
 * 客户端盲目重试 → 双份钱"的根因可观测。<b>只审计不拦截</b>——响应已产生成本，
 * 拦截只是二次浪费。</p>
 *
 * <p><b>审计偏离</b>：{@code SCHEMA_MISMATCH} 不在 {@code AuditEventType} 31 项
 * 可落库枚举（同 C0/T1.1 策略），复用 {@code SYSTEM_MAINTENANCE}，action 标注。</p>
 *
 * <p><b>边界（诚实声明）</b>：本组件做"合法 JSON 可解析性"校验（格式错根因的高频来源）；
 * 完整 JSON Schema 约束校验需引入 schema 校验依赖，随真机联调再评估，不在本卡。</p>
 *
 * @author Trunkline Team
 */
@Component
public final class SchemaValidationFilter {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaValidationFilter.class);

    private final ObjectMapper objectMapper;
    private final ObjectProvider<SavingsProperties> propertiesProvider;
    private final ObjectProvider<SecurityAuditService> auditProvider;

    public SchemaValidationFilter(final ObjectMapper objectMapper,
            final ObjectProvider<SavingsProperties> propertiesProvider,
            final ObjectProvider<SecurityAuditService> auditProvider) {
        this.objectMapper = objectMapper;
        this.propertiesProvider = propertiesProvider;
        this.auditProvider = auditProvider;
    }

    /**
     * 校验响应 body。返回 {@code true} = 通过或未启用；{@code false} = mismatch（已记审计）。
     * 任何内部异常都按通过处理——校验失败不阻断响应链路。
     */
    public boolean validate(final ChatDTO.Request chat, final Object responseBody) {
        try {
            final SavingsProperties properties = propertiesProvider.getIfAvailable();
            if (properties == null || !properties.isOutputSchemaValidationEnabled()) {
                return true; // 开关关闭：零动作
            }
            if (chat == null || chat.options() == null || chat.options().getStructuredOutputs() == null) {
                return true; // 无结构化输出声明，不校验
            }
            final String body = bodyAsString(responseBody);
            if (body == null || body.isBlank()) {
                return true; // 流式 / 非 JSON body：不在本卡范围
            }
            objectMapper.readTree(body);
            return true;
        } catch (final com.fasterxml.jackson.core.JsonProcessingException e) {
            recordMismatch(chat, e.getOriginalMessage());
            return false;
        } catch (final RuntimeException e) {
            LOG.warn("SCHEMA 校验内部异常按通过处理: {}", e.toString());
            return true;
        }
    }

    /** body 安全转字符串；流式（Flux/byte 流对象）返回 null 跳过。 */
    private static String bodyAsString(final Object responseBody) {
        if (responseBody instanceof String s) {
            return s;
        }
        if (responseBody instanceof byte[] bytes) {
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
        return null; // 流式或其他类型：不在本卡校验范围
    }

    /** 记 SCHEMA_MISMATCH 审计（复用可落库类型，action 标注；只审计不拦截）。 */
    private void recordMismatch(final ChatDTO.Request chat, final String parseError) {
        final SecurityAuditService audit = auditProvider == null ? null : auditProvider.getIfAvailable();
        if (audit == null) {
            return;
        }
        try {
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action("SCHEMA_MISMATCH")
                    .resource(chat.model() == null ? "UNKNOWN" : chat.model())
                    .details("SCHEMA_MISMATCH parseError=" + parseError
                            + ", structuredOutputs declared=true")
                    .success(false)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> LOG.debug("SCHEMA_MISMATCH 审计已记录: model={}", chat.model()),
                    e -> LOG.warn("SCHEMA_MISMATCH 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            LOG.warn("发送 SCHEMA_MISMATCH 审计异常: {}", e.toString());
        }
    }
}
