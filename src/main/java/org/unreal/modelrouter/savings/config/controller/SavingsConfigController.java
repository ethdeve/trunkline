package org.unreal.modelrouter.savings.config.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.savings.config.FeatureKillSwitchService;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.ConfigKey;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys.Tier;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 节降成本开关运行时管理端点（C0.2）。
 *
 * <p>只暴露 A/B 类键；C 类标「需重启」。纯 OSS 部署 A 类仍可热改
 * （kill switch 是安全能力，不被商业位锁死；判定依据是多副本与否、不是有无企业端点）。</p>
 *
 * <p><b>审计偏离标注</b>：方案写 {@code SAVINGS_CONFIG_CHANGED}，但审计事件枚举
 * {@code AuditEventType} 当前 31 项可落库类型无此项，新增会触碰 V1 baseline + SHA256
 * 护栏与 B1 哈希链字段冻结。实现复用可落库的 {@code MONITORING_CONFIG_CHANGED}，
 * 在 action / details 中标注 {@code savings.config.changed} 与具体键，待基线扩容后再切独立事件类型。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@RestController
@RequestMapping("/api/config/savings")
@Tag(name = "节降成本配置", description = "A/B 类开关热改、C 类只读与灰度锁三态")
public final class SavingsConfigController {

    /** 审计复用的既有可落库事件类型（见类注释偏离标注）。 */
    private static final String AUDIT_EVENT_TYPE = "MONITORING_CONFIG_CHANGED";
    private static final String AUDIT_ACTION = "savings.config.changed";

    private final SavingsConfigService configService;
    private final FeatureKillSwitchService killSwitchService;
    private final SecurityAuditService auditService;
    /** 定价可用性探针：OSS 默认无价、企业版读 enterprise_model_price（C0.2 B 类价格键门禁）。 */
    private final org.unreal.modelrouter.billing.price.PriceResolver priceResolver;

    public SavingsConfigController(final SavingsConfigService configService,
                                   final FeatureKillSwitchService killSwitchService,
                                   final org.springframework.beans.factory.ObjectProvider<SecurityAuditService>
                                           auditProvider,
                                   final org.springframework.beans.factory.ObjectProvider<
                                           org.unreal.modelrouter.billing.price.PriceResolver> priceResolverProvider) {
        this.configService = configService;
        this.killSwitchService = killSwitchService;
        this.auditService = auditProvider.getIfAvailable();
        this.priceResolver = priceResolverProvider.getIfAvailable();
    }

    /** 查询全部配置项快照（tier/key/value/editable/reason）。 */
    @GetMapping
    @Operation(summary = "查询节降成本配置快照", description = "A/B 可编辑、C 标需重启；含灰度锁三态")
    public Mono<ResponseEntity<RouterResponse<List<Map<String, Object>>>>> list() {
        final List<Map<String, Object>> items = new ArrayList<>();
        for (final ConfigKey key : SavingsConfigKeys.ALL) {
            final Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key.fullKey());
            item.put("tier", key.tier().name());
            item.put("value", readValueForDisplay(key));
            final boolean editable = key.tier() != Tier.C;
            item.put("editable", editable);
            item.put("reason", editable ? "" : "NEEDS_RESTART");
            items.add(item);
        }
        return Mono.just(ResponseEntity.ok(RouterResponse.success(items)));
    }

    /** 热改 A/B 类键；C 类 400、越界 400、多副本 A 类未启用集群事件 409。 */
    @PutMapping
    @Operation(summary = "热改节降成本配置", description = "只接受 A/B 类键，服务端重复校验范围")
    public Mono<ResponseEntity<RouterResponse<Map<String, Object>>>> update(
            @RequestBody final SavingsConfigUpdateRequest request) {
        if (request == null || request.key == null || request.key.isBlank() || request.value == null) {
            return Mono.error(ApiException.of("INVALID_REQUEST", "key 与 value 不能为空"));
        }
        final String fullKey = request.key.trim();
        final ConfigKey key = SavingsConfigKeys.BY_FULL_KEY.get(fullKey);
        if (key == null) {
            return Mono.error(ApiException.of("UNKNOWN_KEY", "未知配置键: " + fullKey));
        }
        if (key.tier() == Tier.C) {
            return Mono.error(ApiException.of("IMMUTABLE_AT_RUNTIME", "C 类键需重启生效，不可热改"));
        }

        // 服务端范围校验（不信任前端）
        final String validationError = validateRange(key, request.value);
        if (validationError != null) {
            return Mono.error(ApiException.of("INVALID_VALUE", validationError));
        }
        // 无价时拒写价格相关 B 类键（PRICE_UNAVAILABLE）——占位实现：由企业价表注入后放开。
        if (key.needsPricing() && key.tier() == Tier.B && !pricingAvailable()) {
            return Mono.error(ApiException.of("PRICE_UNAVAILABLE", "无价格上下文，拒写价格相关键"));
        }

        try {
            configService.set(fullKey, normalizeValue(key, request.value), null);
        } catch (final ApiException e) {
            // DB 兜底层白名单拒绝/持久化失败：原样放行，不吞不改写（R13）。
            return Mono.error(e);
        } catch (final IllegalStateException e) {
            final String code = e.getMessage();
            if ("CLUSTER_EVENTS_DISABLED".equals(code)) {
                return Mono.error(ApiException.of(code,
                        "多副本部署需启用集群事件后才能热改 A 类键", HttpStatus.CONFLICT));
            }
            if ("REDIS_UNAVAILABLE".equals(code)) {
                return Mono.error(ApiException.of(code, "Redis 不可用，拒绝写入 A 类键", HttpStatus.SERVICE_UNAVAILABLE));
            }
            return Mono.error(ApiException.of("WRITE_FAILED", e.getMessage()));
        } catch (final IllegalArgumentException e) {
            return Mono.error(ApiException.of("INVALID_VALUE", e.getMessage()));
        }

        emitAudit(fullKey, String.valueOf(request.value));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", fullKey);
        result.put("value", request.value);
        return Mono.just(ResponseEntity.ok(RouterResponse.success(result, "配置已热更新")));
    }

    // ========== 校验 / 归一化 ==========

    /** 范围校验：比例 [0,1]、TTL>0、threshold-percent [1,100]、次数≥0。 */
    private static String validateRange(final ConfigKey key, final Object raw) {
        try {
            final String s = String.valueOf(raw);
            if (key.fullKey().endsWith("threshold-high") || key.fullKey().endsWith("threshold-low")
                    || key.fullKey().endsWith("ratio") || key.fullKey().endsWith("inflation")
                    || key.fullKey().endsWith("hot-threshold")) {
                final double d = Double.parseDouble(s);
                if (d < 0d || d > 1d) {
                    return "比例值必须在 [0,1]: " + s;
                }
            } else if (key.fullKey().endsWith("threshold-percent")) {
                final int i = Integer.parseInt(s);
                if (i < 1 || i > 100) {
                    return "百分比必须在 [1,100]: " + s;
                }
            } else if (key.fullKey().endsWith("ttl-hours") || key.fullKey().endsWith("ttl-seconds")
                    || key.fullKey().endsWith("escalate-hours")) {
                if (Integer.parseInt(s) <= 0) {
                    return "TTL 必须 > 0: " + s;
                }
            } else if (key.fullKey().endsWith("attempts") || key.fullKey().endsWith("turns")
                    || key.fullKey().endsWith("max-items") || key.fullKey().endsWith("threshold")) {
                if (Integer.parseInt(s) < 0) {
                    return "次数不能为负: " + s;
                }
            }
            // A 类枚举键校验
            if (SavingsConfigKeys.KILL_SWITCH_FEATURE.fullKey().equals(key.fullKey())) {
                FeatureKillSwitchService.FeatureState.valueOf(s.trim().toUpperCase());
            }
            return null;
        } catch (final NumberFormatException e) {
            return "数值格式非法: " + raw;
        } catch (final IllegalArgumentException e) {
            return "枚举值非法: " + raw;
        }
    }

    /** 按 tier 转成合适类型，避免全以字符串存储导致读取侧转换异常。 */
    private static Object normalizeValue(final ConfigKey key, final Object raw) {
        final String s = String.valueOf(raw);
        final String k = key.fullKey();
        if (k.endsWith("threshold-high") || k.endsWith("threshold-low")
                || k.endsWith("ratio") || k.endsWith("inflation") || k.endsWith("hot-threshold")) {
            return new BigDecimal(s);
        }
        if (k.endsWith("threshold-percent") || k.endsWith("ttl-hours") || k.endsWith("ttl-seconds")
                || k.endsWith("escalate-hours") || k.endsWith("attempts") || k.endsWith("turns")
                || k.endsWith("max-items") || k.endsWith("threshold")) {
            return Integer.parseInt(s);
        }
        return s;
    }

    /** 显示值：走统一读入口。 */
    private Object readValueForDisplay(final ConfigKey key) {
        return switch (key.tier()) {
            case A -> configService.getEnum(key.fullKey());
            case B -> displayValueForB(key.fullKey());
            case C -> "";
        };
    }

    /**
     * B 类键显示值：覆盖值优先；无覆盖时回落到 SavingsConfigService 的默认值解析，
     * 避免运维看板把「走代码默认」误显示为空白。按后缀分派到对应 typed getter。
     */
    private Object displayValueForB(final String fullKey) {
        final Object raw = configService.get(fullKey);
        if (raw != null) {
            return raw.toString();
        }
        final String k = fullKey.toLowerCase(java.util.Locale.ROOT);
        // C3（2026-12-14 评审修复）：hot-threshold 写入侧 normalizeValue 按 BigDecimal 归一、
        // 校验侧按 [0,1] 比例值——显示也必须走 getBigDecimal，否则写入 0.5 后刷新看板
        // getInt 抛 NumberFormatException → 500。
        if (k.contains("ratio") || k.contains("threshold-high") || k.contains("threshold-low")
                || k.contains("max-token-inflation") || k.contains("hot-threshold")) {
            return configService.getBigDecimal(fullKey).toPlainString();
        }
        if (k.endsWith(".mode") || k.contains("whitelist")) {
            return configService.getEnum(fullKey);
        }
        if (k.contains("ttl") || k.contains("attempts") || k.contains("turns")
                || k.contains("threshold-percent") || k.contains("max-items")
                || k.contains("seconds") || k.contains("hours") || k.contains("loop-threshold")) {
            return configService.getInt(fullKey);
        }
        final Object fallback = configService.get(fullKey);
        return fallback == null ? "" : fallback.toString();
    }

    /**
     * 价格可用性判定（C0.2 B 类价格键热改门禁）。
     *
     * <p>委托 {@link org.unreal.modelrouter.billing.price.PriceResolver#hasAnyPrice()}：
     * OSS 默认实现恒 false（无价 → 拒写，保持 fail-closed），企业版 FlatPriceResolver
     * 读 {@code enterprise_model_price} 有已定价启用行则 true（放开热改）。
     * 不再是不可能被覆盖的 private 占位实现。</p>
     */
    private boolean pricingAvailable() {
        return priceResolver != null && priceResolver.hasAnyPrice();
    }

    /** 审计留痕（复用既有可落库类型，见类注释）。 */
    private void emitAudit(final String key, final String value) {
        if (auditService == null) {
            log.warn("审计服务未装配，SAVINGS 配置变更仅记应用日志: key={}", key);
            return;
        }
        try {
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .eventType(AUDIT_EVENT_TYPE)
                    .resource("savings-config")
                    .action(AUDIT_ACTION)
                    .details("key=" + key + ", value=" + value)
                    .success(true)
                    .build();
            auditService.recordEvent(event).subscribe(
                    v -> log.debug("SAVINGS 配置变更审计已记录: {}", key),
                    e -> log.warn("记录 SAVINGS 配置变更审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.warn("发送 SAVINGS 配置变更审计异常: {}", e.toString());
        }
    }

    /** 更新请求体。 */
    public static final class SavingsConfigUpdateRequest {
        public String key;
        public Object value;
    }
}
