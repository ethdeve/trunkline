package org.unreal.modelrouter.monitor.tracing.helper;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把控制台写操作路径翻译成可读的操作名（P9-2，上游 3.8.8 #1154 思路借鉴）。
 *
 * <p>入口 span 原本用 {@code 方法 + 原始路径} 作为 operationName，例如
 * {@code PUT /api/config/instance/chat/10}。管理员在链路列表里看到这一串，
 * 仍要在脑子里翻译「改了哪个实例」。写操作改用 {@code config.instance.update}
 * 这类见名知意的名字，便于按「谁改了什么」检索。</p>
 *
 * <p>只覆盖写方法（POST / PUT / PATCH / DELETE）；读请求量大、语义单一，继续用
 * 「方法 + 路径」。规则按本仓实际控制器路由登记，未登记端点回落到原始名字——
 * 宁可名字难看，也不能把两个不同操作映射成同一个名字。</p>
 *
 * <p>控制器路径既可能是 {@code /api/...} 直连，也可能是 {@code /admin/api/...}
 * 代理，两种前缀归一到同一组规则。</p>
 *
 * @author Trunkline Team
 */
public final class ConsoleOperationNames {

    private record Rule(String method, Pattern pattern, String operationName) {
        private Rule(final String method, final String regex, final String operationName) {
            this(method, Pattern.compile(regex), operationName);
        }
    }

    /**
     * 顺序敏感：带尾部动作的路径必须排在通用 {@code /{id}} 之前，
     * 否则 {@code /api/auth/api-keys/{keyId}/rotate} 会被误判成普通更新。
     */
    private static final List<Rule> RULES = Collections.unmodifiableList(List.of(
            // 实例配置
            new Rule("PUT", "^/api/config/instance/([^/]+)/([^/]+)/rate-limit$", "config.instance.rate-limit.update"),
            new Rule("PUT", "^/api/config/instance/([^/]+)/([^/]+)/circuit-breaker$",
                "config.instance.circuit-breaker.update"),
            new Rule("POST", "^/api/config/instance/([^/]+)/([^/]+)/circuit-breaker/reset$",
                "config.instance.circuit-breaker.reset"),
            new Rule("POST", "^/api/config/instance/circuit-breaker/clear-all$",
                "config.instance.circuit-breaker.clear-all"),
            new Rule("POST", "^/api/config/instance/circuit-breaker/reset$",
                "config.instance.circuit-breaker.reset-all"),
            new Rule("PUT", "^/api/config/instance/([^/]+)/([^/]+)$", "config.instance.update"),
            new Rule("DELETE", "^/api/config/instance/([^/]+)/([^/]+)$", "config.instance.delete"),
            new Rule("POST", "^/api/config/instance/([^/]+)$", "config.instance.create"),

            // 服务类型配置
            new Rule("POST", "^/api/config/type/reset$", "config.type.reset"),
            new Rule("POST", "^/api/config/type/services/([^/]+)$", "config.type.instances.create"),
            new Rule("PUT", "^/api/config/type/services/([^/]+)$", "config.type.instances.update"),
            new Rule("DELETE", "^/api/config/type/services/([^/]+)$", "config.type.instances.delete"),

            // 厂商模型配置
            new Rule("POST", "^/api/config/providers/([^/]+)/discover-models$", "config.provider.discover-models"),
            new Rule("POST", "^/api/config/providers/([^/]+)/models$", "config.provider.models.create"),
            new Rule("PUT", "^/api/config/providers/([^/]+)/api-key$", "config.provider.api-key.update"),
            new Rule("PUT", "^/api/config/providers/([^/]+)/status$", "config.provider.status.update"),
            new Rule("PUT", "^/api/config/providers/([^/]+)$", "config.provider.update"),
            new Rule("DELETE", "^/api/config/providers/([^/]+)$", "config.provider.delete"),
            new Rule("POST", "^/api/config/providers$", "config.provider.create"),

            // 配额 / 熔断 / 版本
            new Rule("PUT", "^/api/config/quota/([^/]+)$", "config.quota.model.update"),
            new Rule("DELETE", "^/api/config/quota/([^/]+)$", "config.quota.model.delete"),
            new Rule("PUT", "^/api/config/quota$", "config.quota.update"),
            new Rule("POST", "^/api/config/circuit-breaker/global-config/reset$", "config.circuit-breaker.reset"),
            new Rule("PUT", "^/api/config/circuit-breaker/global-config$", "config.circuit-breaker.update"),
            new Rule("DELETE", "^/api/config/circuit-breaker/history/cleanup$",
                "config.circuit-breaker.history.cleanup"),
            new Rule("POST", "^/api/config/version/apply/([^/]+)$", "config.version.apply"),
            new Rule("DELETE", "^/api/config/version/([^/]+)$", "config.version.delete"),

            // API Key 管理
            new Rule("POST", "^/api/auth/api-keys/import$", "apikey.import"),
            new Rule("POST", "^/api/auth/api-keys/quota/batch-reset$", "apikey.quota.batch-reset"),
            new Rule("POST", "^/api/auth/api-keys/quota/reset-all$", "apikey.quota.reset-all"),
            new Rule("POST", "^/api/auth/api-keys/([^/]+)/reveal$", "apikey.reveal"),
            new Rule("POST", "^/api/auth/api-keys/([^/]+)/rotate$", "apikey.rotate"),
            new Rule("POST", "^/api/auth/api-keys/([^/]+)/reset$", "apikey.reset"),
            new Rule("POST", "^/api/auth/api-keys/([^/]+)/quota/reset$", "apikey.quota.reset"),
            new Rule("PUT", "^/api/auth/api-keys/([^/]+)/quota$", "apikey.quota.update"),
            new Rule("PATCH", "^/api/auth/api-keys/([^/]+)/disable$", "apikey.disable"),
            new Rule("PATCH", "^/api/auth/api-keys/([^/]+)/enable$", "apikey.enable"),
            new Rule("PUT", "^/api/auth/api-keys/([^/]+)$", "apikey.update"),
            new Rule("DELETE", "^/api/auth/api-keys/([^/]+)$", "apikey.delete"),
            new Rule("POST", "^/api/auth/api-keys$", "apikey.create")
    ));

    private ConsoleOperationNames() {
    }

    /**
     * 解析写操作的可读名字。
     *
     * @param method HTTP 方法（大小写不敏感）
     * @param path   请求路径，可带 {@code /admin} 前缀或查询参数
     * @return 可读操作名；读方法或未登记时返回 {@code null}
     */
    public static String resolve(final String method, final String path) {
        if (method == null || path == null || !isWriteMethod(method)) {
            return null;
        }
        final String normalized = stripQueryAndAdminPrefix(path);
        for (final Rule rule : RULES) {
            if (!rule.method().equalsIgnoreCase(method)) {
                continue;
            }
            final Matcher matcher = rule.pattern().matcher(normalized);
            if (matcher.matches()) {
                return rule.operationName();
            }
        }
        return null;
    }

    /**
     * 写方法判定。
     */
    public static boolean isWriteMethod(final String method) {
        if (method == null) {
            return false;
        }
        final String upper = method.toUpperCase(Locale.ROOT);
        return "POST".equals(upper) || "PUT".equals(upper)
                || "PATCH".equals(upper) || "DELETE".equals(upper);
    }

    /**
     * 是否为本类登记过的可读操作名。采样器据此对管理面写操作强制采样。
     */
    public static boolean isKnownOperation(final String operationName) {
        if (operationName == null || operationName.isEmpty()) {
            return false;
        }
        for (final Rule rule : RULES) {
            if (rule.operationName().equals(operationName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 去掉查询参数与 {@code /admin} 前缀，两种入口共用同一套规则。
     */
    public static String stripQueryAndAdminPrefix(final String path) {
        String normalized = path;
        final int queryIndex = normalized.indexOf('?');
        if (queryIndex >= 0) {
            normalized = normalized.substring(0, queryIndex);
        }
        if (normalized.startsWith("/admin/api/")) {
            normalized = normalized.substring("/admin".length());
        }
        return normalized;
    }
}
