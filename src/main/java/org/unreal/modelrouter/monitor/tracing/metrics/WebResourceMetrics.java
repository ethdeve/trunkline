package org.unreal.modelrouter.monitor.tracing.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 静态资源请求指标（P9-5，上游 3.8.8 #1156 思路借鉴）。
 *
 * <p>控制台一打开就是几十个静态请求，全部进 traceStore 会把真正的业务链路挤出去。
 * 常规 2xx/3xx 只累指标不建链；4xx/5xx 才留链路（扫描或失效链接），
 * 且同一客户端同一路径一分钟内至多一条，客户端标识用 SHA-256 指纹，不记录原始 IP。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebResourceMetrics {

    private static final String REQUESTS_TOTAL = "trunkline_web_requests_total";
    private static final String ERRORS_TOTAL = "trunkline_web_errors_total";
    private static final String ERRORS_BY_CLIENT = "trunkline_web_errors_by_client_total";

    private static final long ERROR_TRACE_WINDOW_MILLIS = 60_000L;

    private final MeterRegistry meterRegistry;

    /** key = clientHash + "|" + pathClass，value = 上次建链路的时间戳。 */
    private final Map<String, Long> lastErrorTraceAt = new ConcurrentHashMap<>();

    /**
     * @return true 表示这次异常值得建一条链路；false 表示只记指标
     */
    public boolean record(final ServerWebExchange exchange) {
        final int status = statusOf(exchange);
        final String statusClass = statusClass(status);
        Counter.builder(REQUESTS_TOTAL)
            .description("静态资源请求数（按状态类别）")
            .tag("status_class", statusClass)
            .register(meterRegistry)
            .increment();

        if (status < 400) {
            return false;
        }

        final String pathClass = pathClass(exchange.getRequest().getPath().value());
        final String clientHash = clientHash(exchange);

        Counter.builder(ERRORS_TOTAL)
            .description("静态资源异常请求数（按状态码与路径分类）")
            .tags("status", String.valueOf(status), "path_class", pathClass)
            .register(meterRegistry)
            .increment();
        Counter.builder(ERRORS_BY_CLIENT)
            .description("静态资源异常请求数（按客户端指纹）")
            .tag("client_hash", clientHash)
            .register(meterRegistry)
            .increment();

        final long now = System.currentTimeMillis();
        final String key = clientHash + "|" + pathClass;
        final Long last = lastErrorTraceAt.get(key);
        if (last != null && now - last < ERROR_TRACE_WINDOW_MILLIS) {
            return false;
        }
        lastErrorTraceAt.put(key, now);
        if (lastErrorTraceAt.size() > 5_000) {
            lastErrorTraceAt.clear();
            lastErrorTraceAt.put(key, now);
        }
        return true;
    }

    private static int statusOf(final ServerWebExchange exchange) {
        var statusCode = exchange.getResponse().getStatusCode();
        return statusCode != null ? statusCode.value() : 200;
    }

    private static String statusClass(final int status) {
        if (status < 300) {
            return "2xx";
        }
        if (status < 400) {
            return "3xx";
        }
        return status < 500 ? "4xx" : "5xx";
    }

    /** 路径归一：带哈希的文件名收敛成 :file，避免基数爆炸。 */
    private static String pathClass(final String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        final String[] parts = path.split("/");
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) {
                continue;
            }
            final String segment = parts[i];
            final boolean last = i == parts.length - 1;
            sb.append('/');
            if (last && segment.contains(".") && i > 1) {
                sb.append(":file");
            } else if (segment.matches(".*[0-9].*") && segment.length() > 12) {
                sb.append(":id");
            } else {
                sb.append(segment);
            }
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    private static String clientHash(final ServerWebExchange exchange) {
        final InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        final String raw = remote != null && remote.getAddress() != null
            ? remote.getAddress().getHostAddress() : "unknown";
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "unknown";
        }
    }
}
