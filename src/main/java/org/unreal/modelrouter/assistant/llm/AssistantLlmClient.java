/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.config.AssistantConfigService;
import org.unreal.modelrouter.assistant.config.AssistantSystemKeyService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 助手 LLM 客户端（方案 §3.2）——走自家网关 loopback（dogfooding）。
 *
 * <p>凭证由 {@link AssistantCredentialResolver} 从服务端系统 key 解密取回（真实过
 * {@code validateApiKey}），不再依赖环境变量；内部身份经 {@code X-Assistant-Actor}
 * 传递（服务端从 principal 生成，防伪造）。可用模型来自接入管理（已接入厂商），
 * 助手不直连第三方端点——厂商接入/凭证统一由接入管理负责。</p>
 *
 * <p><b>响应式纪律</b>：WebClient 全链路，禁止 block()；超时由上层 fail-soft。
 * base-url / model 每次调用都重读配置，配合配置热改即时生效、无需重启。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Service
public final class AssistantLlmClient {

    /**
     * 旧环境变量名（v3.4 起不再依赖，保留常量仅为部署脚本/历史测试兼容）。
     *
     * @deprecated 系统 key 由 {@link AssistantCredentialResolver} 从服务端解密取回
     */
    @Deprecated
    public static final String API_KEY_ENV = "TRUNKLINE_ASSISTANT_API_KEY";

    private final AssistantConfigService config;
    private final ObjectMapper mapper;
    private final String serverPort;
    private final AssistantCredentialResolver credentialResolver;
    private final AssistantSystemKeyService systemKeyService;

    @org.springframework.beans.factory.annotation.Autowired
    public AssistantLlmClient(final AssistantConfigService config,
                              final ObjectMapper mapper,
                              @Value("${server.port:8080}") final String serverPort,
                              final AssistantCredentialResolver credentialResolver,
                              final AssistantSystemKeyService systemKeyService) {
        this.config = config;
        this.mapper = mapper;
        this.serverPort = serverPort;
        this.credentialResolver = credentialResolver;
        this.systemKeyService = systemKeyService;
    }

    /** 兼容测试/极简上下文：无凭证解析器时仅纯逻辑可用（isAvailable=false）。 */
    AssistantLlmClient(final AssistantConfigService config, final ObjectMapper mapper, final String serverPort) {
        this(config, mapper, serverPort, null, null);
    }

    /** 凭证是否就绪（系统 key 不存在/未启用时降级）。 */
    public boolean isAvailable() {
        try {
            final String key = apiKey();
            return key != null && !key.isBlank();
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /** 补全结果：全文 + 网关回执的真实 tokens（usage.total_tokens，缺失为 0）。 */
    public record Completion(String text, int totalTokens) {
    }

    /** 非流式补全：返回全文与真实 tokens；失败由上层降级。 */
    public Mono<Completion> complete(final List<Map<String, String>> messages,
                                     final int maxTokens, final String actorId) {
        return ensureCredential()
                .flatMap(key -> {
                    final Map<String, Object> body = buildBody(messages, maxTokens, false);
                    return client().post()
                            .uri("/v1/chat/completions")
                            .headers(h -> applyHeaders(h, actorId, key))
                            .contentType(MediaType.APPLICATION_JSON)
                            .bodyValue(body)
                            .retrieve()
                            .bodyToMono(String.class)
                            .timeout(Duration.ofSeconds(timeoutSeconds()))
                            .map(resp -> new Completion(extractContent(resp), extractTotalTokens(resp)));
                })
                .doOnError(e -> log.warn("AI 补全失败，降级: {}", e.toString()));
    }

    /**
     * 流式补全：返回逐 chunk 的 delta 文本（原生 SSE），上层做 chunk 级 guardrail。
     * chunk 的解析交给 retrieve() 后的 bodyToFlux(String)，网关 stream=true 返回逐帧 data。
     */
    public Flux<String> stream(final List<Map<String, String>> messages,
                               final int maxTokens, final String actorId) {
        return ensureCredential()
                .flatMapMany(key -> {
                    final Map<String, Object> body = buildBody(messages, maxTokens, true);
                    return client().post()
                            .uri("/v1/chat/completions")
                            .headers(h -> applyHeaders(h, actorId, key))
                            .accept(MediaType.TEXT_EVENT_STREAM)
                            .contentType(MediaType.APPLICATION_JSON)
                            .bodyValue(body)
                            .retrieve()
                            .bodyToFlux(String.class)
                            .timeout(Duration.ofSeconds(timeoutSeconds()))
                            .map(this::extractDelta)
                            .filter(s -> !s.isEmpty())
                            .transform(f -> Flux.defer(() -> {
                                final ThinkStripper stripper = new ThinkStripper();
                                return f.concatMap(chunk -> Flux.fromIterable(stripper.feed(chunk)))
                                        .concatWith(Flux.defer(() -> Flux.fromIterable(stripper.flush())))
                                        .filter(s -> !s.isEmpty());
                            }));
                })
                .doOnError(e -> log.warn("AI 流式补全失败，降级: {}", e.toString()));
    }

    /**
     * P1 截图提问：把图片以 OpenAI 多模态 {@code image_url}（data URI）交给模型识别，
     * 返回识别出的报错文字。非多模态模型会返回空串或报错，由上层降级为「请手动输入」。
     *
     * <p>图片大小上限 2MB（base64 后约 2.7MB，避免撑爆网关请求体）；只走 loopback，
     * 凭证、限流与审计与文本问答同源。</p>
     */
    public Mono<String> recognizeImage(final String dataUri, final String actorId) {
        if (dataUri == null || dataUri.isBlank() || dataUri.length() > 2_800_000) {
            return Mono.just("");
        }
        return ensureCredential()
                .flatMap(key -> {
                    final Map<String, Object> text = new LinkedHashMap<>();
                    text.put("type", "text");
                    text.put("text", "请识别这张报错截图里的文字，原样输出可见的错误提示与关键配置名；"
                            + "只输出识别到的文字，不要解释、不要补充知识库内容。");
                    final Map<String, Object> image = new LinkedHashMap<>();
                    image.put("type", "image_url");
                    final Map<String, Object> url = new LinkedHashMap<>();
                    url.put("url", dataUri);
                    image.put("image_url", url);
                    final Map<String, Object> contentMessage = new LinkedHashMap<>();
                    contentMessage.put("role", "user");
                    contentMessage.put("content", List.of(text, image));

                    final Map<String, Object> body = new LinkedHashMap<>();
                    body.put("model", resolveModel());
                    body.put("messages", List.of(contentMessage));
                    body.put("stream", false);
                    body.put("max_tokens", ROUTE_MAX_TOKENS_RECOGNIZE);
                    body.put("temperature", 0d);

                    return client().post()
                            .uri("/v1/chat/completions")
                            .headers(h -> applyHeaders(h, actorId, key))
                            .contentType(MediaType.APPLICATION_JSON)
                            .bodyValue(body)
                            .retrieve()
                            .bodyToMono(String.class)
                            .timeout(Duration.ofSeconds(timeoutSeconds()))
                            .map(this::extractContent)
                            .onErrorReturn("");
                })
                .doOnError(e -> log.warn("截图识别失败，降级为手动输入: {}", e.toString()))
                .onErrorReturn("");
    }

    private static final int ROUTE_MAX_TOKENS_RECOGNIZE = 400;

    /**
     * 状态化内联思考段剥离器（每次流一个实例，包级可见便于单测）。
     *
     * <p>思考内容若走 {@code reasoning_content} 字段，{@link #extractDelta} 已天然忽略；
     * 若上游把思考以内联 {@code <think>} 标签混在 content 里（vLLM 未开 reasoning parser
     * 的常见形态），在此做跨 chunk 剥离——标签可能被流拆到任意字节边界，缓冲拼齐再判，
     * 思考段整体不进回答流。</p>
     */
    static final class ThinkStripper {

        private static final String OPEN = "<think>";
        private static final String CLOSE = "</think>";

        private final StringBuilder buf = new StringBuilder();
        private boolean inThink;

        /** 喂入一个 chunk，返回本次可下发的文本段（可能为空列表）。 */
        List<String> feed(final String chunk) {
            final List<String> out = new ArrayList<>(2);
            buf.append(chunk);
            for (;;) {
                if (inThink) {
                    final int end = buf.indexOf(CLOSE);
                    if (end < 0) {
                        // 思考段未闭合：只保留尾部 CLOSE 长度的字符，防 "</think" 被拆半截漏判
                        if (buf.length() > CLOSE.length()) {
                            buf.delete(0, buf.length() - CLOSE.length());
                        }
                        return out;
                    }
                    buf.delete(0, end + CLOSE.length());
                    inThink = false;
                    continue;
                }
                final int start = buf.indexOf(OPEN);
                if (start < 0) {
                    final int len = buf.length();
                    // 尾部可能是 OPEN 的半截前缀，留到下一 chunk 拼齐
                    final int cut = partialTagPrefix(buf.substring(Math.max(0, len - OPEN.length())));
                    if (cut == 0) {
                        out.add(buf.toString());
                        buf.setLength(0);
                    } else if (cut < len) {
                        out.add(buf.substring(0, len - cut));
                        buf.delete(0, len - cut);
                    }
                    // cut == len：整个缓冲都是半截标签前缀，全部留下等下一 chunk
                    return out;
                }
                if (start > 0) {
                    out.add(buf.substring(0, start));
                }
                buf.delete(0, start + OPEN.length());
                inThink = true;
            }
        }

        /** 流末冲刷：思考段外的残留缓冲（非半截标签前缀）原样下发。 */
        List<String> flush() {
            final String rest = buf.toString();
            buf.setLength(0);
            if (!inThink && !rest.isEmpty() && partialTagPrefix(rest) < rest.length()) {
                return List.of(rest);
            }
            return List.of();
        }

        /** s 末尾有多少字符恰好是 OPEN 的前缀（0=无；上限 OPEN 长度）。 */
        private static int partialTagPrefix(final String s) {
            for (int len = Math.min(OPEN.length(), s.length()); len > 0; len--) {
                if (s.endsWith(OPEN.substring(0, len))) {
                    return len;
                }
            }
            return 0;
        }
    }

    /**
     * 确保系统 key 存在并取回明文（响应式）：先幂等 ensure，再从权威对象解密。
     * 任何失败转 {@link LlmUnavailable}，由编排层 fail-soft 降级。
     */
    private Mono<String> ensureCredential() {
        return systemKeyService.ensureSystemKey()
                .flatMap(keyId -> {
                    try {
                        return Mono.just(credentialResolver.resolve(keyId));
                    } catch (final AssistantCredentialResolver.CredentialUnavailable e) {
                        return Mono.error(new LlmUnavailable("LLM 系统凭证未就绪: " + e.getMessage()));
                    }
                });
    }

    /** 每次调用新建 client 并重读 base-url，使配置热改即时生效。 */
    private WebClient client() {
        return WebClient.builder().baseUrl(resolveBaseUrl()).build();
    }

    /** loopback-url 占位符按实际端口替换，不硬编码 8080。 */
    String resolveBaseUrl() {
        final String raw = config.get(AssistantConfigKeys.LOOPBACK_URL);
        return raw.replace("${server.port:8080}", serverPort)
                .replace("${server.port}", serverPort);
    }

    /** generator-model 留空直接用 fallback-model（诚实降级）。 */
    public String resolveModel() {
        final String generator = config.get(AssistantConfigKeys.GENERATOR_MODEL);
        if (generator != null && !generator.isBlank()) {
            return generator;
        }
        return config.get(AssistantConfigKeys.FALLBACK_MODEL);
    }

    private Map<String, Object> buildBody(final List<Map<String, String>> messages,
                                          final int maxTokens, final boolean stream) {
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", resolveModel());
        body.put("messages", messages);
        body.put("stream", stream);
        body.put("max_tokens", maxTokens);
        body.put("temperature", 0.3d);
        return body;
    }

    /** 真实身份 Bearer + actor（不靠任何可伪造的豁免头）。 */
    private void applyHeaders(final HttpHeaders h, final String actorId, final String key) {
        h.set(HttpHeaders.AUTHORIZATION, "Bearer " + key);
        h.set("X-Assistant-Actor", actorId == null ? "unknown" : actorId);
    }

    /** 凭证取自服务端系统 key（权威对象解密）；供 isAvailable 同步探测。 */
    private String apiKey() {
        try {
            return credentialResolver.resolve(AssistantSystemKeyService.SYSTEM_KEY_ID);
        } catch (final AssistantCredentialResolver.CredentialUnavailable e) {
            throw new IllegalStateException(e.getMessage());
        }
    }

    private int timeoutSeconds() {
        return config.getInt(AssistantConfigKeys.TIMEOUT_SECONDS);
    }

    private String extractContent(final String response) {
        try {
            final JsonNode root = mapper.readTree(response);
            final JsonNode content = root.path("choices").path(0).path("message").path("content");
            return content.isMissingNode() ? "" : content.asText();
        } catch (final Exception e) {
            log.warn("AI 响应解析失败: {}", e.toString());
            return "";
        }
    }

    /** 提取网关回执的真实消耗 tokens（usage.total_tokens；缺失/异常为 0）。 */
    int extractTotalTokens(final String response) {
        try {
            return mapper.readTree(response).path("usage").path("total_tokens").asInt(0);
        } catch (final Exception e) {
            return 0;
        }
    }

    /** 流式无 usage 回执（未开 include_usage），按字符数粗估（中文≈2字符/词元），成本页标注估算。 */
    public static int estimateTokens(final String text) {
        return text == null || text.isEmpty() ? 0 : Math.max(1, text.length() / 2);
    }

    private String extractDelta(final String sseFrame) {
        try {
            String data = sseFrame;
            if (data.startsWith("data:")) {
                data = data.substring(5).trim();
            }
            data = data.trim();
            if (data.isEmpty() || "[DONE]".equals(data)) {
                return "";
            }
            final JsonNode root = mapper.readTree(data);
            final JsonNode delta = root.path("choices").path(0).path("delta").path("content");
            return delta.isMissingNode() ? "" : delta.asText();
        } catch (final Exception e) {
            return "";
        }
    }

    /** AI 层不可用信号（凭证缺失/未配置）——由编排层转兜底文案。 */
    public static final class LlmUnavailable extends RuntimeException {
        public LlmUnavailable(final String message) {
            super(message);
        }
    }
}
