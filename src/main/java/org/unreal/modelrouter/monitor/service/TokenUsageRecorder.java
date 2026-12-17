package org.unreal.modelrouter.monitor.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.auth.security.service.ApiKeyService;
import org.unreal.modelrouter.monitor.dto.SavingAttributionFacts;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;
import org.unreal.modelrouter.auth.security.model.JwtAuthentication;
import org.unreal.modelrouter.enterprise.config.TenantContextHolder;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.unreal.modelrouter.savings.governance.TaskAttributionContext;
import org.unreal.modelrouter.savings.governance.TaskAttributionHolder;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDateTime;

/**
 * Token 使用量记录服务
 * 用于在请求处理完成后异步记录 Token 使用量
 *
 * @author JAiRouter Team
 * @modified Trunkline Team
 */
@Slf4j
@Service
public class TokenUsageRecorder {

    private final TokenUsageService tokenUsageService;
    /** AI 助手系统 key 判定（延迟解析避循环依赖；可空=测试/极简上下文）。 */
    private final ObjectProvider<ApiKeyService> apiKeyServiceProvider;

    /** 测试/极简上下文：无系统 key 概念，普通用量照记。 */
    public TokenUsageRecorder(final TokenUsageService tokenUsageService) {
        this(tokenUsageService, null);
    }

    /** 生产注入：ObjectProvider 延迟解析 ApiKeyService。 */
    @org.springframework.beans.factory.annotation.Autowired
    public TokenUsageRecorder(final TokenUsageService tokenUsageService,
                              final ObjectProvider<ApiKeyService> apiKeyServiceProvider) {
        this.tokenUsageService = tokenUsageService;
        this.apiKeyServiceProvider = apiKeyServiceProvider;
    }

    /**
     * 异步记录 Token 使用量
     */
    public void recordTokenUsageAsync(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs) {

        // T0.1：同步段取归因快照（异步段 ThreadLocal 必丢，故先快照再透传）
        final TaskAttributionContext attribution = TaskAttributionHolder.getOrEmpty();

        // 异步获取当前用户信息并记录
        ReactiveSecurityContextHolder.getContext()
            .map(SecurityContext::getAuthentication)
            .filter(auth -> auth instanceof JwtAuthentication)
            .map(auth -> (JwtAuthentication) auth)
            .map(JwtAuthentication::getPrincipal)
            .map(principal -> principal != null ? principal.toString() : null)
            .defaultIfEmpty(null)
            .publishOn(Schedulers.boundedElastic())
            .subscribe(
                userId -> {
                    // 阻塞写入（JPA）不得落在非阻塞线程上（issue #115）
                    if (Schedulers.isInNonBlockingThread()) {
                        Schedulers.boundedElastic().schedule(() -> doRecordTokenUsage(
                            serviceType, modelName, provider, instanceName, instanceUrl,
                            promptTokens, completionTokens, totalTokens, traceId,
                            userId, isSuccess, errorCode, errorMessage, responseTimeMs, attribution
                        ));
                        return;
                    }
                    doRecordTokenUsage(
                        serviceType, modelName, provider, instanceName, instanceUrl,
                        promptTokens, completionTokens, totalTokens, traceId,
                        userId, isSuccess, errorCode, errorMessage, responseTimeMs, attribution
                    );
                },
                error -> log.error("获取用户信息失败", error)
            );
    }

    /**
     * 执行 Token 使用量记录（无用户认证）
     *
     * <p><b>线程语义（issue #115）</b>：落库链路（JPA {@code @Transactional} 写入）是阻塞调用，
     * 而调用方位于 {@code doOnComplete} 等 Reactor 非阻塞线程（Netty 事件循环）上时，
     * 把工作整体交给 {@link Schedulers#boundedElastic()} 执行后立即返回；
     * 非 Reactor 线程仍内联执行，保持“方法返回即已落库”的既有语义。</p>
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs) {
        recordTokenUsageNoAuth(serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId, clientIp,
                isSuccess, errorCode, errorMessage, responseTimeMs, null);
    }

    /**
     * 执行 Token 使用量记录（无用户认证，带虚拟模型归属与调用者身份）。
     *
     * <p>v3.5 Trunkline：{@code virtualModel} 记录请求命中的虚拟模型（模型分组 / 池名），
     * 是「团队用量」按虚拟模型统计的归属依据；为 {@code null} 时该行归入「未归类」。</p>
     *
     * <p>v3.5 Trunkline 修复：{@code userId} 记录调用者（JWT 用户名 / 密钥持有人）。
     * <b>这一项是「团队用量」能否出数的前提</b>——
     * {@code aggregateByMonthUserVirtualModel} 的 WHERE 里有 {@code userId IS NOT NULL}，
     * 此前本方法把 userId 硬编码为 {@code null}，导致所有用量行都被那条 WHERE 过滤掉，
     * 团队用量恒为 0（调用观测读的是另一张表，所以不受影响）。</p>
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel) {
        recordTokenUsageNoAuth(serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId, clientIp,
                isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel, null);
    }

    /**
     * 执行 Token 使用量记录（无用户认证，带虚拟模型归属与调用者身份）。
     *
     * @param virtualModel 请求命中的虚拟模型（模型分组 / 池名），可为 {@code null}
     * @param userId       调用者（JWT 用户名 / 密钥持有人），可为 {@code null}（未知调用方）
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel,
            final String userId) {
        recordTokenUsageNoAuth(serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId, clientIp,
                isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel, userId, null);
    }

    /**
     * 执行 Token 使用量记录（无用户认证，全量归因字段）。
     *
     * <p>v3.5 Trunkline（issue #713）：{@code apiKeyId} 记录命中的 API Key，
     * 是「按 Key 计费归因」的依据——此前本链路构造 DTO 未写 {@code apiKeyId}，
     * {@code token_usage.api_key_id} 恒 NULL。控制台 JWT 登录态没有 API Key，
     * 传 {@code null} 是正确语义（勿用用户名顶替）。</p>
     *
     * @param virtualModel 请求命中的虚拟模型（模型分组 / 池名），可为 {@code null}
     * @param userId       调用者（JWT 用户名 / 密钥持有人），可为 {@code null}（未知调用方）
     * @param apiKeyId     命中的 API Key ID，可为 {@code null}（无密钥调用）
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel,
            final String userId,
            final String apiKeyId) {
        recordTokenUsageNoAuth(serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId, clientIp,
                isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel, userId, apiKeyId,
                null);
    }

    /**
     * 执行 Token 使用量记录（无用户认证，全量归因字段 + 元数据）。
     *
     * <p>issue #712：{@code metadata} 用于承载 {@code {"estimated":true}} 标记——
     * 响应缺 usage 或 total≤0 时按响应文本估算 token（HAN/2、其余/4，与流式同系数），
     * 定案口径「估算仅配额兜底，不作对外计费依据」：账单/报表对估算行只记请求数、
     * 不展示金额或显著标注。无元数据传 {@code null}（落库 metadata 为空，与既有行为一致）。</p>
     *
     * @param metadata 附加元数据 JSON 文本（如 {@code "{"estimated":true}"}），可为 {@code null}
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel,
            final String userId,
            final String apiKeyId,
            final String metadata) {

        // v4.1：委托第 6 重载补 cacheHitTokens=null；末参传「原 metadata」而非 null，
        // 阻塞路径的 {"estimated":true} 标记必须保留（DoD 13）。
        recordTokenUsageNoAuth(serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId, clientIp,
                isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel,
                userId, apiKeyId, metadata, null);
    }

    /**
     * 执行 Token 使用量记录（无用户认证，全量归因字段 + 元数据 + 缓存命中数）。
     *
     * <p>v4.1 高级计价：在 metadata 之后追加 {@code cacheHitTokens}，供落库时点取价
     * 按缓存命中拆算加权 effective 价。<b>对外签名与上一重载逐字一致（userId 第 16 位），
     * 仅末尾加一参</b>；底层 doRecord 的 userId 在第 11 位，委托时重排（存量惯例如此）。</p>
     *
     * @param metadata       附加元数据 JSON 文本（如 {@code "{"estimated":true}"}），可为 {@code null}
     * @param cacheHitTokens 缓存命中 token 数，可为 {@code null}（无缓存命中）
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel,
            final String userId,
            final String apiKeyId,
            final String metadata,
            final Long cacheHitTokens) {
        // S8：旧重载传空事实，逐字段回归（五列保持 null）
        recordTokenUsageNoAuth(serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId, clientIp,
                isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel, userId, apiKeyId,
                metadata, cacheHitTokens, SavingAttributionFacts.EMPTY);
    }

    /**
     * 全量重载 + S8 归因事实（同步段快照）。
     *
     * <p>末位追加而非改写旧签名：存量调用点（含测试）零改动；无事实时走
     * {@link SavingAttributionFacts#EMPTY}，落库行为与改前逐字段一致。</p>
     */
    public void recordTokenUsageNoAuth(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel,
            final String userId,
            final String apiKeyId,
            final String metadata,
            final Long cacheHitTokens,
            final SavingAttributionFacts attributionFacts) {

        // T0.1：同步段取归因快照（异步段 ThreadLocal 必丢，故先快照再透传）
        final TaskAttributionContext attribution = TaskAttributionHolder.getOrEmpty();

        // 阻塞 JPA 写入不得阻塞 EventLoop（issue #115）；委托时 userId 从第 16 位重排到第 11 位
        if (Schedulers.isInNonBlockingThread()) {
            Schedulers.boundedElastic().schedule(() -> doRecordTokenUsageWithClientIp(
                serviceType, modelName, provider, instanceName, instanceUrl,
                promptTokens, completionTokens, totalTokens, traceId,
                clientIp, userId, isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel,
                apiKeyId, metadata, cacheHitTokens, attribution, attributionFacts
            ));
            return;
        }
        doRecordTokenUsageWithClientIp(
            serviceType, modelName, provider, instanceName, instanceUrl,
            promptTokens, completionTokens, totalTokens, traceId,
            clientIp, userId, isSuccess, errorCode, errorMessage, responseTimeMs, virtualModel,
            apiKeyId, metadata, cacheHitTokens, attribution, attributionFacts
        );
    }

    /**
     * 执行 Token 使用量记录
     */
    private void doRecordTokenUsage(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String userId,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final TaskAttributionContext attribution) {

        try {
            TokenUsageRecordDTO record = TokenUsageRecordDTO.builder()
                    .serviceType(serviceType)
                    .modelName(modelName)
                    .provider(provider)
                    .instanceName(instanceName)
                    .instanceUrl(instanceUrl)
                    .promptTokens(promptTokens != null ? promptTokens : 0L)
                    .completionTokens(completionTokens != null ? completionTokens : 0L)
                    .totalTokens(totalTokens != null ? totalTokens : 0L)
                    .traceId(traceId)
                    .userId(userId)
                    .tenantId(TenantContextHolder.currentTenantId())
                    .isSuccess(isSuccess)
                    .errorCode(errorCode)
                    .errorMessage(errorMessage)
                    .responseTimeMs(responseTimeMs)
                    .occurredAt(LocalDateTime.now())
                    // T0.1：异步段只读同步段快照，不读 ThreadLocal
                    .taskId(attribution.taskId())
                    .businessLine(attribution.businessLine())
                    .feature(attribution.feature())
                    .costCenter(attribution.costCenter())
                    .build();

            tokenUsageService.recordTokenUsage(record);
            log.debug("Token usage recorded: model={}, totalTokens={}, serviceType={}, userId={}",
                    modelName, totalTokens, serviceType, userId);
        } catch (Exception e) {
            log.error("Failed to record token usage for model: {}", modelName, e);
        }
    }

    /**
     * 执行 Token 使用量记录（带客户端 IP）
     */
    private void doRecordTokenUsageWithClientIp(
            final String serviceType,
            final String modelName,
            final String provider,
            final String instanceName,
            final String instanceUrl,
            final Long promptTokens,
            final Long completionTokens,
            final Long totalTokens,
            final String traceId,
            final String clientIp,
            final String userId,
            final Boolean isSuccess,
            final String errorCode,
            final String errorMessage,
            final Long responseTimeMs,
            final String virtualModel,
            final String apiKeyId,
            final String metadata,
            final Long cacheHitTokens,
            final TaskAttributionContext attribution,
            final SavingAttributionFacts attributionFacts) {

        try {
            // AI 助手系统 key 的消耗不写普通 token_usage——企业额外成本在助手侧审计
            // （AssistantAuditService.metadata.tokens）独立核算，普通账单天然干净。
            // 判定基于认证主体 apiKeyId + 服务端 metadata.system，不看任何请求头，不可伪造。
            if (isAssistantSystemKey(apiKeyId)) {
                log.debug("助手系统 key 用量跳过普通账单记账: apiKeyId={}, tokens={}", apiKeyId, totalTokens);
                return;
            }
            final SavingAttributionFacts facts = attributionFacts != null
                    ? attributionFacts : SavingAttributionFacts.EMPTY;
            TokenUsageRecordDTO record = TokenUsageRecordDTO.builder()
                    .serviceType(serviceType)
                    .modelName(modelName)
                    .provider(provider)
                    .instanceName(instanceName)
                    .instanceUrl(instanceUrl)
                    .promptTokens(promptTokens != null ? promptTokens : 0L)
                    .completionTokens(completionTokens != null ? completionTokens : 0L)
                    .totalTokens(totalTokens != null ? totalTokens : 0L)
                    .cacheHitTokens(cacheHitTokens)
                    .traceId(traceId)
                    .clientIp(clientIp)
                    .userId(userId)
                    .virtualModel(virtualModel)
                    // issue #713: 计费归因——按 Key 统计的归属依据
                    .apiKeyId(apiKeyId)
                    .tenantId(TenantContextHolder.currentTenantId())
                    .isSuccess(isSuccess)
                    .errorCode(errorCode)
                    .errorMessage(errorMessage)
                    .responseTimeMs(responseTimeMs)
                    // issue #712: estimated=true 等元数据透传（账单侧区分估算行）
                    // v2.1 T2：S5 拒写 trace 由调用方（TokenUsageExtractor）在同步段合入
                    // metadata 后透传——本类不再消费 ThreadLocal（WebFlux 下守卫线程与
                    // 落库线程不同，ThreadLocal 会丢且残留串请求）
                    .metadata(metadata)
                    .occurredAt(LocalDateTime.now())                    // T0.1：异步段只读同步段快照，不读 ThreadLocal
                    .taskId(attribution.taskId())
                    .businessLine(attribution.businessLine())
                    .feature(attribution.feature())
                    .costCenter(attribution.costCenter())
                    // S8：只读同步段快照；EMPTY 时五列保持 null（逐字段回归）
                    .savingApplied(facts.savingApplied())
                    .originalModel(facts.originalModel())
                    .routedModel(facts.routedModel())
                    .retryCount(facts.retryCount())
                    .build();

            tokenUsageService.recordTokenUsage(record);
            log.debug("Token usage recorded: model={}, totalTokens={}, serviceType={}, clientIp={}",
                    modelName, totalTokens, serviceType, clientIp);
        } catch (Exception e) {
            log.error("Failed to record token usage for model: {}", modelName, e);
        }
    }

    /** 是否 AI 助手系统 key（服务端 metadata.system 判定；无 provider / 异常时按普通用量处理）。 */
    private boolean isAssistantSystemKey(final String apiKeyId) {
        if (apiKeyId == null || apiKeyId.isBlank() || apiKeyServiceProvider == null) {
            return false;
        }
        try {
            final ApiKeyService apiKeyService = apiKeyServiceProvider.getIfAvailable();
            return apiKeyService != null && apiKeyService.isSystemKey(apiKeyId);
        } catch (final RuntimeException e) {
            log.warn("系统 key 判定失败，按普通用量记账: {}", e.toString());
            return false;
        }
    }
}
