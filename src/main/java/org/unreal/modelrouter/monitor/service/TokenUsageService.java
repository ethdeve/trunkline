package org.unreal.modelrouter.monitor.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.unreal.modelrouter.billing.price.PriceQuote;
import org.unreal.modelrouter.billing.price.PriceResolver;
import org.unreal.modelrouter.enterprise.config.TenantContextHolder;
import org.unreal.modelrouter.enterprise.spi.BillingProvider;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;
import org.unreal.modelrouter.monitor.dto.TokenUsageStatisticsDTO;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;
import org.unreal.modelrouter.savings.attribution.SavingAttributionService;
import org.unreal.modelrouter.savings.attribution.UsageSnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Token 使用量统计服务
 * 提供 Token 使用量的记录、查询和统计功能
 *
 * @author JAiRouter Team
 * @modified Trunkline Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenUsageService {

    private final TokenUsageRepository tokenUsageRepository;

    /** v4.1 高级计价：mergePricingDetail 合并 metadata 用的静态 ObjectMapper（无状态、线程安全）。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 价格解析 SPI（O1 成交价快照 + O2 未定价 ≠ ¥0）。
     *
     * <p>落库时点取价固化进快照列；社区版默认 {@code CommunityPriceResolver}（恒空价，
     * 用量按「待定价」记录），商业版可覆盖为阶梯 / 时段 / 议价策略。取不到价 →
     * {@code priceMissing=true} 单列「待定价」，<b>绝不静默按 ¥0</b>。</p>
     */
    private final PriceResolver priceResolver;

    /**
     * 商业计费扩展点（O7-b 计费接线）。OSS 侧 {@code NoopBillingProvider} 恒注册（只记账不扣费），
     * 企业 jar 注入真实实现后自动接管。判空仅为无 Spring 装配的单元测试兜底。
     */
    private final BillingProvider billingProvider;

    /**
     * S8 省钱归因服务（C 类开关 + 企业版 calculator SPI 汇总点）。
     *
     * <p>字段注入而非追加构造参数：本类有 3 参构造的存量单测与插件装配，
     * 追加 final 构造参数会造成源码/二进制双重破坏；本类不是 {@code @Configuration}，
     * 不经 CGLIB 代理，字段注入可靠。判空仅为无 Spring 装配的单测兜底。</p>
     */
    @Autowired(required = false)
    private SavingAttributionService savingAttributionService;

    /**
     * 自代理（2026-12 评审修复）：{@code recordTokenUsage} 的吞异常必须落在<b>事务边界之外</b>。
     * 旧实现 {@code @Transactional} + 方法内 catch：save 的持久化异常（如约束冲突）会把
     * Hibernate 事务标记 rollback-only，catch 吞掉后提交仍抛 {@code UnexpectedRollbackException}
     * 冒泡到请求链路。现在外层入口（无事务）catch，内层 {@code doRecordTokenUsage}（事务）
     * 让异常正常回滚后传出，降级干净、不再冒泡。{@code @Lazy} 防自引用循环依赖。
     */
    @Autowired
    @Lazy
    private TokenUsageService self;

    /**
     * 记录 Token 使用量（计量旁路：失败只记日志，绝不影响请求结果）。
     *
     * <p><b>2026-12 评审修复</b>：本方法不再标 {@code @Transactional} —— 吞异常必须落在
     * 事务边界之外。旧实现事务内 catch：save 的持久化异常把事务标记 rollback-only，
     * 提交时仍以 {@code UnexpectedRollbackException} 冒泡。现在真实落库走代理调用的
     * {@link #doRecordTokenUsage(TokenUsageRecordDTO)}（独立事务、异常向外传），
     * 本方法在外层统一降级。</p>
     *
     * @param record Token 使用量记录
     */
    public void recordTokenUsage(TokenUsageRecordDTO record) {
        // self 为 null（无 Spring 装配的单元测试）时直调自身：行为与拆分前等价
        final TokenUsageService target = self != null ? self : this;
        try {
            target.doRecordTokenUsage(record);
        } catch (Exception e) {
            log.error("Failed to record token usage (计量旁路降级，不影响请求结果)", e);
        }
    }

    /**
     * 真实落库（事务边界：失败向上抛、由外层 {@link #recordTokenUsage(TokenUsageRecordDTO)}
     * 统一降级）。拆分原因见外层方法注释。
     *
     * @param record Token 使用量记录
     */
    @Transactional
    public void doRecordTokenUsage(TokenUsageRecordDTO record) {
        // O1 成交价快照：DTO 显式携带的快照优先（企业链路透传），否则落库时点取价固化。
        // 计价键与账单口径一致：instance_name 优先，回落 model_name。
        final PriceSnapshot snapshot = resolvePriceSnapshot(record);
            // 缓存命中 token 无条件固化进 metadata（社区版 / 未命中计价规则也留痕），
            // 供逐笔账单明细展示「缓存 token」列；fail-soft，不阻断计量主流程。
            record.setMetadata(mergeCacheTokens(record.getMetadata(), record.getCacheHitTokens()));

            // ===== S8 省钱归因（T4.10）=====
            // 开关关闭 / 服务未装配：五列全部留 null，与改前逐字段一致（审计守卫）。
            final boolean s8Enabled = savingAttributionService != null && savingAttributionService.isEnabled();
            final Boolean savingApplied = s8Enabled ? record.getSavingApplied() : null;
            final String originalModel = s8Enabled ? record.getOriginalModel() : null;
            final String routedModel = s8Enabled ? record.getRoutedModel() : null;
            BigDecimal savedAmount = null;
            String priceSource = null;
            if (s8Enabled) {
                final int retryCount = record.getRetryCount() != null ? record.getRetryCount() : 0;
                record.setMetadata(mergeAttributionRetry(record.getMetadata(), retryCount));
                final long prompt = record.getPromptTokens() != null ? record.getPromptTokens() : 0L;
                final long completion = record.getCompletionTokens() != null ? record.getCompletionTokens() : 0L;
                final long cached = record.getCacheHitTokens() != null ? record.getCacheHitTokens() : 0L;
                final UsageSnapshot usage = new UsageSnapshot(
                        record.getTenantId(), originalModel, routedModel,
                        prompt, completion, cached,
                        snapshot.version() != null ? snapshot.version() : "UNKNOWN",
                        null, null, null, retryCount);
                // 金额只由企业版 SavingCalculator 产出；无实现/无价 → empty → 列留 null（待定价）
                savedAmount = savingAttributionService.computeWithCalculator(usage).orElse(null);
                if (savedAmount != null) {
                    priceSource = "enterprise-saving"
                            + (snapshot.version() != null ? ":" + snapshot.version() : "");
                }
            }
            TokenUsageEntity entity = TokenUsageEntity.builder()
                    .traceId(record.getTraceId())
                    .serviceType(record.getServiceType())
                    .modelName(record.getModelName())
                    .virtualModel(record.getVirtualModel())
                    .provider(record.getProvider())
                    .instanceName(record.getInstanceName())
                    .instanceUrl(record.getInstanceUrl())
                    .promptTokens(record.getPromptTokens() != null ? record.getPromptTokens() : 0L)
                    .completionTokens(record.getCompletionTokens() != null ? record.getCompletionTokens() : 0L)
                    .totalTokens(record.getTotalTokens() != null ? record.getTotalTokens() : 0L)
                    .apiKeyId(record.getApiKeyId())
                    .tenantId(record.getTenantId() != null && !record.getTenantId().isBlank()
                            ? record.getTenantId()
                            : org.unreal.modelrouter.enterprise.noop.SingleTenantContext.DEFAULT_TENANT_ID)
                    .userId(record.getUserId())
                    .clientIp(record.getClientIp())
                    .isSuccess(record.getIsSuccess())
                    .errorCode(record.getErrorCode())
                    .errorMessage(record.getErrorMessage())
                    .responseTimeMs(record.getResponseTimeMs())
                    .occurredAt(record.getOccurredAt() != null ? record.getOccurredAt() : LocalDateTime.now())
                    .metadata(record.getMetadata())
                    .priceInputSnapshot(snapshot.priceInput())
                    .priceOutputSnapshot(snapshot.priceOutput())
                    .priceVersion(snapshot.version())
                    .priceMissing(snapshot.missing())
                    // T0.1 / G1：任务级归因标签（DTO 已在同步段快照，异步段落库只读快照）
                    .taskId(record.getTaskId())
                    .businessLine(record.getBusinessLine())
                    .feature(record.getFeature())
                    .costCenter(record.getCostCenter())
                    // S8 省钱归因：金额无价时为 null（待定价 ≠ ¥0）
                    .savingApplied(savingApplied)
                    .originalModel(originalModel)
                    .routedModel(routedModel)
                    .savedAmount(savedAmount)
                    .priceSource(priceSource)
                    .build();

            tokenUsageRepository.save(entity);

            // O7-b 计费接线：事务提交后扣费（见 registerBillingAfterCommit 注释）
            registerBillingAfterCommit(record, snapshot);

            log.debug("Token usage recorded: model={}, totalTokens={}, serviceType={}, priceMissing={}",
                    record.getModelName(), record.getTotalTokens(), record.getServiceType(), snapshot.missing());
    }

    /**
     * O7-b 计费接线：在<b>主事务提交后</b>向 {@link BillingProvider} 上报扣费。
     *
     * <p>为什么不在事务体内扣费：① 事务内若 charge 内部触发 JPA 持久化异常，事务被标记
     * rollback-only，提交时抛 {@code UnexpectedRollbackException}，请求照样失败；② 事务内
     * 扣费与落库不同步（用量已提交、扣费丢失），对账必差。afterCommit 时主事务已提交，
     * 「降级不阻断」才是真话。</p>
     *
     * <p>未定价 ≠ ¥0（O7-b 验收）：{@code priceMissing} 或快照不完整（半价快照）的用量
     * <b>不上报</b>，按待定价留在账本（账单侧已单列），绝不按 0 元扣费。</p>
     */
    private void registerBillingAfterCommit(final TokenUsageRecordDTO record, final PriceSnapshot snapshot) {
        if (billingProvider == null) {
            return;
        }
        // 【P1-2 估算行不计费，2026-11-29】issue #712 定案口径：估算仅配额兜底，不作对外计费依据。
        // 阻塞路径（TokenUsageExtractor）与流式路径（StreamingRequestProcessor）的估算行
        // 都会带 metadata {"estimated":true} 标记；计费侧读到该标记必须跳过上报，
        // 否则响应缺 usage 时按文本估算的 token 会被扣真钱。fail-soft：metadata 非 JSON
        // 或解析异常一律按「非估算」处理（宁多计一次可对账的真实用量，不吞真实计费）。
        if (isEstimatedMetadata(record.getMetadata())) {
            log.info("本笔用量为估算行（metadata.estimated=true），按口径不作对外计费依据，跳过计费上报: "
                            + "model={}, instanceName={}, traceId={}",
                    record.getModelName(), record.getInstanceName(), record.getTraceId());
            return;
        }
        if (snapshot.missing() || snapshot.priceInput() == null || snapshot.priceOutput() == null) {
            log.info("本笔用量待定价（价格缺失或快照不完整），跳过计费上报: model={}, instanceName={}",
                    record.getModelName(), record.getInstanceName());
            return;
        }
        final BillingProvider.BillingEntry entry = toBillingEntry(record, snapshot);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    chargeSafely(entry);
                }
            });
        } else {
            // 无事务上下文（单测 / 非事务调用点）：直接扣费
            chargeSafely(entry);
        }
    }

    /** charge 失败只允许降级记日志，绝不向上抛（扣费失败不阻断已成功的调用）。 */
    private void chargeSafely(final BillingProvider.BillingEntry entry) {
        try {
            billingProvider.charge(entry);
        } catch (Exception e) {
            log.warn("计费扣减失败，已降级放行: username={}, model={}, cost={}, cause={}",
                    entry.username(), entry.model(), entry.cost(), e.getMessage());
        }
    }

    /**
     * 【P1-2 估算行不计费，2026-11-29】判定 metadata 是否携带 {@code {"estimated":true}} 标记。
     *
     * <p>标记由 TokenUsageExtractor（阻塞路径）与 StreamingRequestProcessor（流式路径）写入，
     * 落库前还会被 {@link #mergeCacheTokens} / {@link #mergePricingDetail} 合并进兄弟键，
     * 故必须按 JSON 解析而不是字符串包含。解析异常 → false（fail-soft，按非估算放行计费）。</p>
     */
    static boolean isEstimatedMetadata(final String metadata) {
        if (metadata == null || metadata.isBlank()) {
            return false;
        }
        try {
            final com.fasterxml.jackson.databind.JsonNode root = MAPPER.readTree(metadata);
            return root != null && root.isObject() && root.path("estimated").asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 构造计费条目：cost 直接取 O1 成交价快照计算（企业链路显式快照优先的议价结果同样生效），
     * tenantId 从 {@link TenantContextHolder} 透传，model 与账单聚合口径一致（instance_name 回落 model_name）。
     */
    private BillingProvider.BillingEntry toBillingEntry(final TokenUsageRecordDTO record, final PriceSnapshot snapshot) {
        final long prompt = record.getPromptTokens() != null ? record.getPromptTokens() : 0L;
        final long completion = record.getCompletionTokens() != null ? record.getCompletionTokens() : 0L;
        final long total = record.getTotalTokens() != null ? record.getTotalTokens() : prompt + completion;
        // cost = (prompt×输入价 + completion×输出价) / 1000（单价按千 token 计价，与账单 computeAmount 口径一致）
        final BigDecimal cost = snapshot.priceInput().multiply(BigDecimal.valueOf(prompt))
                .add(snapshot.priceOutput().multiply(BigDecimal.valueOf(completion)))
                .divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
        final String pricingKey = record.getInstanceName() != null && !record.getInstanceName().isBlank()
                ? record.getInstanceName() : record.getModelName();
        // B2：traceId 是真实账本的幂等键，必须与落库的 token_usage.trace_id 同源，
        // 否则调用方重试 / 事务补偿会导致同一笔用量被重复扣费（3.2 #8a）。
        // 评审修复（中危）：计费租户必须与落库行同源（record.getTenantId() 显式快照），
        // ThreadLocal 只是回落——REST 直调 / 跨线程落库时 ThreadLocal 与记录不一致会扣错租户。
        final String billingTenantId = record.getTenantId() != null && !record.getTenantId().isBlank()
                ? record.getTenantId() : TenantContextHolder.currentTenantId();
        return new BillingProvider.BillingEntry(
                record.getTraceId(), billingTenantId,
                record.getUserId(), pricingKey, cost, total);
    }

    /**
     * 成交价快照解析结果（内部载体）。
     */
    private record PriceSnapshot(java.math.BigDecimal priceInput,
                                 java.math.BigDecimal priceOutput,
                                 String version,
                                 boolean missing) {
    }

    /**
     * 解析成交价快照：显式快照优先 → PriceResolver 取价 → 取不到则标缺失（未定价 ≠ ¥0）。
     */
    private PriceSnapshot resolvePriceSnapshot(final TokenUsageRecordDTO record) {
        // 1) 调用方显式携带的快照优先。P0-5：必须两侧同时齐全，半价快照按「未定价」处理，
        //    绝不按 0 补齐（completionTokens * NULL 在 SQL 里会变 NULL，金额失真）。
        if (record.getPriceInputSnapshot() != null && record.getPriceOutputSnapshot() != null) {
            return new PriceSnapshot(record.getPriceInputSnapshot(), record.getPriceOutputSnapshot(),
                    record.getPriceVersion() != null ? record.getPriceVersion() : "explicit", false);
        }
        // 2) 落库时点取价：计价键 = instance_name（厂商模型）优先，回落 model_name（与账单聚合口径一致）
        final String pricingKey = record.getInstanceName() != null && !record.getInstanceName().isBlank()
                ? record.getInstanceName() : record.getModelName();
        try {
            // v4.1：组合返回取价——缓存命中数走参数位，落库时点算加权 effective 价与精确分项。
            // 租户 ID 仅作上下文兼容字段（高级规则全局唯一、不看租户；存量价格表的租户回落逻辑保留不动）。
            final PriceResolver.PricingContext ctx = PriceResolver.PricingContext.of(
                    TenantContextHolder.currentTenantId(), pricingKey);
            final long prompt = record.getPromptTokens() == null ? 0L : record.getPromptTokens();
            final long completion = record.getCompletionTokens() == null ? 0L : record.getCompletionTokens();
            final long cached = record.getCacheHitTokens() == null ? 0L : record.getCacheHitTokens();

            // ifPresent 是回调，不能用方法级 return；holder 承接后再统一返回
            final AtomicReference<PriceSnapshot> snapshotRef = new AtomicReference<>();
            if (priceResolver != null) {
                priceResolver.resolvePricing(ctx, prompt, completion, cached).ifPresent(result -> {
                    // [R-1] 精确分项合并进 metadata，fail-soft：合并异常只 warn，绝不降级为「未定价」
                    if (result.detail() != null && result.detail().exactCost() != null) {
                        try {
                            record.setMetadata(mergePricingDetail(record.getMetadata(), result.detail(), pricingKey));
                        } catch (Exception e) {
                            log.warn("pricingDetail 合并失败，metadata 保持原值: model={}, cause={}",
                                    pricingKey, e.getMessage());
                        }
                    }
                    PriceQuote q = result.quote();
                    snapshotRef.set(new PriceSnapshot(q.priceInput(), q.priceOutput(), q.version(), false));
                });
            }
            if (snapshotRef.get() != null) {
                return snapshotRef.get();
            }
        } catch (Exception e) {
            // 取价异常不阻断计量（O2：计量层永不阻断），按缺失处理并告警
            log.warn("价格解析失败，本笔用量按待定价处理: model={}, instanceName={}, cause={}",
                    record.getModelName(), record.getInstanceName(), e.getMessage());
        }
        // 3) 未定价：标记缺失，账单侧单列「待定价」——绝不静默 ¥0
        return new PriceSnapshot(null, null, null, true);
    }

    /**
     * v4.1 [R-1]：把企业侧精确分项合并进 metadata.pricingDetail。
     *
     * <p>铁律 10——读旧 JSON 合并后写回，绝不能丢 {@code estimated:true} 兄弟键；
     * 旧值非 JSON / 数组时 warn 后重建；金额字段由企业侧 BigDecimal.toPlainString() 原样给出。</p>
     */
    private static String mergePricingDetail(String oldJson, PriceResolver.PriceDetail d, String pricingKey) {
        ObjectNode root;
        try {
            root = oldJson == null || oldJson.isBlank() ? MAPPER.createObjectNode()
                    : (ObjectNode) MAPPER.readTree(oldJson);   // 非 JSON / 数组 → ClassCastException → catch 重建
        } catch (Exception e) {
            log.warn("metadata 非 JSON，重建后写 pricingDetail: {}", e.getMessage());
            root = MAPPER.createObjectNode();
        }
        ObjectNode detail = root.withObject("pricingDetail");   // 只写子对象，estimated 等兄弟键不动
        if (d.mode()            != null) detail.put("mode", d.mode());
        if (d.effectiveInput()  != null) detail.put("effectiveInput", d.effectiveInput());
        if (d.cacheMissAmount() != null) detail.put("cacheMissAmount", d.cacheMissAmount());
        if (d.cacheHitAmount()  != null) detail.put("cacheHitAmount", d.cacheHitAmount());
        if (d.exactCost()       != null) detail.put("exactCost", d.exactCost());
        if (d.cacheTokens() > 0) {
            detail.put("cacheTokens", d.cacheTokens());
            if (d.cacheHitUnitPrice() != null)  detail.put("cacheHitUnitPrice", d.cacheHitUnitPrice());
            if (d.cacheMissUnitPrice()!= null)  detail.put("cacheMissUnitPrice", d.cacheMissUnitPrice());
        }
        detail.put("pricingKey", pricingKey);
        return root.toString();
    }

    /**
     * v4.2：把缓存命中 token 固化进 metadata 顶层 {@code cacheTokens}，与计价命中无关。
     *
     * <p>逐笔账单明细的「缓存 token」列读这里；社区版 / 未命中计价规则同样留痕。
     * fail-soft：metadata 非 JSON 时重建，仅保留 cacheTokens；无命中数则原样返回。</p>
     */
    private static String mergeCacheTokens(String oldJson, Long cacheHitTokens) {
        if (cacheHitTokens == null || cacheHitTokens <= 0) return oldJson;
        ObjectNode root;
        try {
            root = oldJson == null || oldJson.isBlank() ? MAPPER.createObjectNode()
                    : (ObjectNode) MAPPER.readTree(oldJson);
        } catch (Exception e) {
            log.warn("metadata 非 JSON，重建后仅写 cacheTokens: {}", e.getMessage());
            root = MAPPER.createObjectNode();
        }
        root.put("cacheTokens", cacheHitTokens);
        return root.toString();
    }

    /**
     * S8：把重试次数固化进 {@code metadata.attribution.retryCount}（审计用，非落库列）。
     *
     * <p>沿用 {@link #mergeCacheTokens} 的合并纪律：写子对象不动 estimated / pricingDetail /
     * cacheTokens 兄弟键；metadata 非 JSON 时重建，无重试时不写。fail-soft。</p>
     */
    private static String mergeAttributionRetry(final String oldJson, final int retryCount) {
        if (retryCount <= 0) {
            return oldJson;
        }
        ObjectNode root;
        try {
            root = oldJson == null || oldJson.isBlank() ? MAPPER.createObjectNode()
                    : (ObjectNode) MAPPER.readTree(oldJson);
        } catch (Exception e) {
            log.warn("metadata 非 JSON，重建后仅写 attribution.retryCount: {}", e.getMessage());
            root = MAPPER.createObjectNode();
        }
        root.withObject("attribution").put("retryCount", retryCount);
        return root.toString();
    }

    /**
     * 批量记录 Token 使用量。
     *
     * <p><b>2026-12 评审修复</b>：不再包整体事务、逐条经 {@link #recordTokenUsage(TokenUsageRecordDTO)}
     * 降级——旧实现批内一条记录的持久化异常把整个事务标记 rollback-only，其余已 save 的记录
     * 提交时集体 {@code UnexpectedRollbackException} 失败。逐条独立事务后，单条失败只丢该条
     * （日志可见），其余照常落库。</p>
     *
     * @param records Token 使用量记录列表
     */
    public void recordTokenUsageBatch(List<TokenUsageRecordDTO> records) {
        if (records == null) {
            return;
        }
        for (TokenUsageRecordDTO record : records) {
            recordTokenUsage(record);
        }
    }

    /**
     * 获取 Token 使用量统计信息
     *
     * @param startTime 开始时间
     * @param endTime   结束时间
     * @return 统计信息 DTO
     */
    /**
     * 把分组金额查询的 {@code [groupKey, cost]} 行转成 分组键→金额字符串 的查找表。
     *
     * <p>金额列可能为 {@code null}（该分组无任何可计价行，未定价≠¥0）——此时不写进 map，
     * 调用方对缺失键保持 {@code null}，前端据此隐藏金额。金额统一 2 位 HALF_UP，
     * 与头部卡 totalCost / 「我的账单」同口径。</p>
     */
    private Map<String, String> buildGroupCostMap(List<Object[]> rows) {
        Map<String, String> map = new HashMap<>();
        if (rows == null) {
            return map;
        }
        for (Object[] row : rows) {
            if (row == null || row.length < 2 || row[0] == null || row[1] == null) {
                continue;
            }
            if (row[1] instanceof BigDecimal cost) {
                map.put(String.valueOf(row[0]), cost.setScale(2, RoundingMode.HALF_UP).toPlainString());
            }
        }
        return map;
    }

    @Transactional(readOnly = true)
    public TokenUsageStatisticsDTO getTokenUsageStatistics(LocalDateTime startTime, LocalDateTime endTime) {
        // 设置默认时间范围
        LocalDateTime effectiveStartTime = startTime != null ? startTime : LocalDateTime.now().minusDays(7);
        LocalDateTime effectiveEndTime = endTime != null ? endTime : LocalDateTime.now();

        // 构建统计 DTO
        TokenUsageStatisticsDTO dto = TokenUsageStatisticsDTO.builder()
                .startTime(effectiveStartTime)
                .endTime(effectiveEndTime)
                .build();

        // 基本统计
        // issue #714：totalRequests（成功率分母）改用同窗口计数。修复前用 countAllUsage()
        // 统计全表，窗口远小于全表时成功率被严重稀释（全表 1000 / 窗口 10 / 成功 7 → 旧 0.7%、新 70%）。
        dto.setTotalRequests(tokenUsageRepository.countByTimeRange(effectiveStartTime, effectiveEndTime));
        dto.setTotalTokens(tokenUsageRepository.countTotalTokensByTimeRange(effectiveStartTime, effectiveEndTime));
        dto.setSuccessfulRequests(tokenUsageRepository.countSuccessByTimeRange(effectiveStartTime, effectiveEndTime));
        dto.setFailedRequests(tokenUsageRepository.countFailedByTimeRange(effectiveStartTime, effectiveEndTime));
        dto.setAvgResponseTimeMs(tokenUsageRepository.avgResponseTimeByTimeRange(effectiveStartTime, effectiveEndTime));

        // 计算输入输出 token（需要单独查询）
        List<Object[]> tokenDetails =
                tokenUsageRepository.countTokensByServiceType(effectiveStartTime, effectiveEndTime);
        long totalPrompt = 0L;
        long totalCompletion = 0L;
        for (Object[] row : tokenDetails) {
            totalPrompt += (Long) row[2];
            totalCompletion += (Long) row[3];
        }
        dto.setTotalPromptTokens(totalPrompt);
        dto.setTotalCompletionTokens(totalCompletion);

        // 平台总览 Token 卡金额（v0.4.0）：与「我的账单」同口径，按 O1 快照价求和。
        // 未定价用量不计入；窗口内无任何已定价用量时置 null，前端据此隐藏金额（绝不显示 ¥0）。
        List<Object[]> pricedAmount = tokenUsageRepository.sumPricedAmountByTimeRange(
                effectiveStartTime, effectiveEndTime);
        if (pricedAmount != null && !pricedAmount.isEmpty() && pricedAmount.get(0) != null) {
            Object[] row = pricedAmount.get(0);
            BigDecimal cost = row[0] instanceof BigDecimal ? (BigDecimal) row[0] : BigDecimal.ZERO;
            long pricedCount = row[1] instanceof Number ? ((Number) row[1]).longValue() : 0L;
            if (pricedCount > 0) {
                dto.setTotalCost(cost.setScale(2, RoundingMode.HALF_UP).toPlainString());
                dto.setPricedCount(pricedCount);
            }
        }

        // 计算成功率
        if (dto.getTotalRequests() > 0) {
            dto.setSuccessRate((double) dto.getSuccessfulRequests() / dto.getTotalRequests() * 100);
        } else {
            dto.setSuccessRate(0.0);
        }

        // 按模型统计（附该模型快照金额，费用视图按 cost 列渲染/排序）
        List<Object[]> byModel = tokenUsageRepository.countTokensByModel(effectiveStartTime, effectiveEndTime);
        Map<String, String> modelCost = buildGroupCostMap(
                tokenUsageRepository.sumPricedAmountByModel(effectiveStartTime, effectiveEndTime));
        List<TokenUsageStatisticsDTO.ModelTokenStats> modelStats = new ArrayList<>();
        for (Object[] row : byModel) {
            String modelName = (String) row[0];
            Long totalTokens = (Long) row[1];
            Long promptTokens = (Long) row[2];
            Long completionTokens = (Long) row[3];
            Long requestCount = (Long) row[4];
            Double avgTokensPerRequest = requestCount > 0 ? (double) totalTokens / requestCount : 0.0;

            modelStats.add(new TokenUsageStatisticsDTO.ModelTokenStats(
                    modelName, totalTokens, promptTokens, completionTokens, requestCount,
                    avgTokensPerRequest, modelCost.get(modelName)));
        }
        dto.setByModel(modelStats);

        // 按服务类型统计（附快照金额）
        List<Object[]> byServiceType =
                tokenUsageRepository.countTokensByServiceType(effectiveStartTime, effectiveEndTime);
        Map<String, String> serviceTypeCost = buildGroupCostMap(
                tokenUsageRepository.sumPricedAmountByServiceType(effectiveStartTime, effectiveEndTime));
        List<TokenUsageStatisticsDTO.ServiceTypeStats> serviceTypeStats = new ArrayList<>();
        for (Object[] row : byServiceType) {
            String serviceType = (String) row[0];
            Long totalTokens = (Long) row[1];
            Long promptTokens = (Long) row[2];
            Long completionTokens = (Long) row[3];
            Long requestCount = (Long) row[4];

            serviceTypeStats.add(new TokenUsageStatisticsDTO.ServiceTypeStats(
                    serviceType, totalTokens, promptTokens, completionTokens, requestCount,
                    serviceTypeCost.get(serviceType)));
        }
        dto.setByServiceType(serviceTypeStats);

        // 按提供商统计
        List<Object[]> byProvider = tokenUsageRepository.countTokensByProvider(effectiveStartTime, effectiveEndTime);
        List<TokenUsageStatisticsDTO.ProviderStats> providerStats = new ArrayList<>();
        for (Object[] row : byProvider) {
            String provider = (String) row[0];
            Long totalTokens = (Long) row[1];
            Long requestCount = (Long) row[2];

            providerStats.add(new TokenUsageStatisticsDTO.ProviderStats(provider, totalTokens, requestCount));
        }
        dto.setByProvider(providerStats);

        // 按日期统计（附快照金额，近 30 天趋势费用序列）
        List<Object[]> byDay = tokenUsageRepository.countTokensByDay(effectiveStartTime, effectiveEndTime);
        Map<String, String> dayCost = buildGroupCostMap(
                tokenUsageRepository.sumPricedAmountByDay(effectiveStartTime, effectiveEndTime));
        List<TokenUsageStatisticsDTO.DailyStats> dailyStats = new ArrayList<>();
        for (Object[] row : byDay) {
            String date = (String) row[0];
            Long totalTokens = (Long) row[1];
            Long promptTokens = (Long) row[2];
            Long completionTokens = (Long) row[3];
            Long requestCount = (Long) row[4];

            dailyStats.add(new TokenUsageStatisticsDTO.DailyStats(
                    date, totalTokens, promptTokens, completionTokens, requestCount, dayCost.get(date)));
        }
        dto.setByDay(dailyStats);

        // 按周统计
        List<Object[]> byWeek = tokenUsageRepository.countTokensByWeek(effectiveStartTime, effectiveEndTime);
        List<TokenUsageStatisticsDTO.WeeklyStats> weeklyStats = new ArrayList<>();
        for (Object[] row : byWeek) {
            Integer year = (Integer) row[0];
            Integer week = (Integer) row[1];
            Long totalTokens = (Long) row[2];
            Long promptTokens = (Long) row[3];
            Long completionTokens = (Long) row[4];
            Long requestCount = (Long) row[5];
            String weekLabel = year + "-W" + String.format("%02d", week);

            weeklyStats.add(new TokenUsageStatisticsDTO.WeeklyStats(
                    year, week, totalTokens, promptTokens, completionTokens, requestCount, weekLabel));
        }
        dto.setByWeek(weeklyStats);

        // 按月统计
        List<Object[]> byMonth = tokenUsageRepository.countTokensByMonth(effectiveStartTime, effectiveEndTime);
        List<TokenUsageStatisticsDTO.MonthlyStats> monthlyStats = new ArrayList<>();
        for (Object[] row : byMonth) {
            Integer year = (Integer) row[0];
            Integer month = (Integer) row[1];
            Long totalTokens = (Long) row[2];
            Long promptTokens = (Long) row[3];
            Long completionTokens = (Long) row[4];
            Long requestCount = (Long) row[5];
            String monthLabel = year + "-" + String.format("%02d", month);

            monthlyStats.add(new TokenUsageStatisticsDTO.MonthlyStats(
                    year, month, totalTokens, promptTokens, completionTokens, requestCount, monthLabel));
        }
        dto.setByMonth(monthlyStats);

        // 按小时统计
        List<Object[]> byHour = tokenUsageRepository.countTokensByHour(effectiveStartTime, effectiveEndTime);
        List<TokenUsageStatisticsDTO.HourlyStats> hourlyStats = new ArrayList<>();
        for (Object[] row : byHour) {
            Integer hour = (Integer) row[0];
            Long totalTokens = (Long) row[1];
            Long requestCount = (Long) row[2];
            String hourLabel = String.format("%02d:00", hour);

            hourlyStats.add(new TokenUsageStatisticsDTO.HourlyStats(hour, totalTokens, requestCount, hourLabel));
        }
        dto.setByHour(hourlyStats);

        // 按 API Key 统计（可选）
        List<Object[]> byApiKey = tokenUsageRepository.countTokensByApiKey(effectiveStartTime, effectiveEndTime);
        List<TokenUsageStatisticsDTO.ApiKeyStats> apiKeyStats = new ArrayList<>();
        for (Object[] row : byApiKey) {
            String apiKeyId = (String) row[0];
            Long totalTokens = (Long) row[1];
            Long requestCount = (Long) row[2];

            apiKeyStats.add(new TokenUsageStatisticsDTO.ApiKeyStats(apiKeyId, totalTokens, requestCount));
        }
        dto.setByApiKey(apiKeyStats);

        // 按用户统计（附快照金额，用户 Top5 / 部门汇总费用视图）
        List<Object[]> byUser = tokenUsageRepository.countTokensByUser(effectiveStartTime, effectiveEndTime);
        Map<String, String> userCost = buildGroupCostMap(
                tokenUsageRepository.sumPricedAmountByUser(effectiveStartTime, effectiveEndTime));
        List<TokenUsageStatisticsDTO.UserStats> userStats = new ArrayList<>();
        for (Object[] row : byUser) {
            String userId = (String) row[0];
            Long totalTokens = (Long) row[1];
            Long requestCount = (Long) row[2];

            userStats.add(new TokenUsageStatisticsDTO.UserStats(
                    userId, totalTokens, requestCount, userCost.get(userId)));
        }
        dto.setByUser(userStats);

        return dto;
    }

    /**
     * 获取最近的使用记录
     *
     * @param limit 最大数量
     * @return 使用记录列表
     */
    @Transactional(readOnly = true)
    public List<TokenUsageEntity> getRecentUsage(int limit) {
        return tokenUsageRepository.findRecentUsage(Math.min(limit, 100));
    }

    /**
     * 获取指定模型的最近使用记录
     *
     * @param modelName 模型名称
     * @param limit     最大数量
     * @return 使用记录列表
     */
    @Transactional(readOnly = true)
    public List<TokenUsageEntity> getRecentUsageByModel(String modelName, int limit) {
        return tokenUsageRepository.findRecentUsageByModel(modelName, Math.min(limit, 100));
    }

    /**
     * 删除过期使用记录
     *
     * @param cutoffTime 截止时间
     * @return 删除的数量
     */
    @Transactional
    public int deleteOldUsageRecords(LocalDateTime cutoffTime) {
        log.info("删除截止时间 {} 之前的 Token 使用记录", cutoffTime);
        return tokenUsageRepository.deleteByOccurredAtBefore(cutoffTime);
    }

    /**
     * 获取模型使用量排名
     *
     * @param startTime 开始时间
     * @param endTime   结束时间
     * @param limit     最大数量
     * @return 模型使用量排名
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getTopModels(LocalDateTime startTime, LocalDateTime endTime, int limit) {
        List<Object[]> results = tokenUsageRepository.countTokensByModel(startTime, endTime);
        List<Map<String, Object>> topModels = new ArrayList<>();

        for (int i = 0; i < Math.min(limit, results.size()); i++) {
            Object[] row = results.get(i);
            Map<String, Object> modelInfo = new HashMap<>();
            modelInfo.put("rank", i + 1);
            modelInfo.put("modelName", row[0]);
            modelInfo.put("totalTokens", row[1]);
            modelInfo.put("promptTokens", row[2]);
            modelInfo.put("completionTokens", row[3]);
            modelInfo.put("requestCount", row[4]);
            topModels.add(modelInfo);
        }

        return topModels;
    }

    /**
     * 获取服务类型使用量排名
     *
     * @param startTime 开始时间
     * @param endTime   结束时间
     * @param limit     最大数量
     * @return 服务类型使用量排名
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getTopServiceTypes(LocalDateTime startTime, LocalDateTime endTime, int limit) {
        List<Object[]> results = tokenUsageRepository.countTokensByServiceType(startTime, endTime);
        List<Map<String, Object>> topServiceTypes = new ArrayList<>();

        for (int i = 0; i < Math.min(limit, results.size()); i++) {
            Object[] row = results.get(i);
            Map<String, Object> serviceInfo = new HashMap<>();
            serviceInfo.put("rank", i + 1);
            serviceInfo.put("serviceType", row[0]);
            serviceInfo.put("totalTokens", row[1]);
            serviceInfo.put("promptTokens", row[2]);
            serviceInfo.put("completionTokens", row[3]);
            serviceInfo.put("requestCount", row[4]);
            topServiceTypes.add(serviceInfo);
        }

        return topServiceTypes;
    }
}
