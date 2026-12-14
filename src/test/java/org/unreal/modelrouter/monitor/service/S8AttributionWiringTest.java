package org.unreal.modelrouter.monitor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.monitor.dto.SavingAttributionFacts;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;
import org.unreal.modelrouter.router.adapter.BaseAdapter;
import org.unreal.modelrouter.router.adapter.request.TokenUsageExtractor;
import org.unreal.modelrouter.router.handler.ServiceRequestHandler;
import org.unreal.modelrouter.savings.attribution.SavingAttributionService;
import org.unreal.modelrouter.savings.attribution.SavingCalculator;
import org.unreal.modelrouter.savings.attribution.UsageSnapshot;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * S8 归因接线测试：事实字段落库 + 开关回归 + 采集点判定（步骤一 B）。
 */
@DisplayName("T4.10 S8 归因接线测试")
class S8AttributionWiringTest {

    @SuppressWarnings("unchecked")
    private static SavingAttributionService attributionService(final boolean enabled, final SavingCalculator calc) {
        final SavingsProperties props = new SavingsProperties();
        props.setSavingAttributionEnabled(enabled);
        final ObjectProvider<SavingCalculator> provider = mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(calc);
        return new SavingAttributionService(provider, props);
    }

    private static TokenUsageService service(final SavingAttributionService attribution) {
        final TokenUsageRepository repo = mock(TokenUsageRepository.class);
        final TokenUsageService service = new TokenUsageService(repo, null, null);
        ReflectionTestUtils.setField(service, "savingAttributionService", attribution);
        return service;
    }

    private static TokenUsageRecordDTO record(final SavingAttributionFacts facts) {
        return TokenUsageRecordDTO.builder()
                .traceId("t-1").serviceType("CHAT").modelName("cheap-model")
                .promptTokens(100L).completionTokens(20L).totalTokens(120L)
                .savingApplied(facts.savingApplied())
                .originalModel(facts.originalModel())
                .routedModel(facts.routedModel())
                .retryCount(facts.retryCount())
                .build();
    }

    /** 测试里 repo 是构造参数，反射取回以免重复 mock 定义。 */
    private static TokenUsageRepository mockRepository(final TokenUsageService service) {
        return (TokenUsageRepository) ReflectionTestUtils.getField(service, "tokenUsageRepository");
    }

    @Test
    @DisplayName("开关开启：事实字段落库，金额由 calculator 产出")
    void factsAndAmountPersisted() {
        final TokenUsageService service = service(attributionService(true,
                snapshot -> Optional.of(new BigDecimal("0.42"))));
        service.doRecordTokenUsage(record(new SavingAttributionFacts("big-model", "cheap-model", true, 1)));
        // 直接取 captor 需通过 repo；用 verify 重新捕获
        final ArgumentCaptor<TokenUsageEntity> captor = ArgumentCaptor.forClass(TokenUsageEntity.class);
        verify(mockRepository(service)).save(captor.capture());
        final TokenUsageEntity entity = captor.getValue();
        assertTrue(entity.getSavingApplied());
        assertEquals("big-model", entity.getOriginalModel());
        assertEquals("cheap-model", entity.getRoutedModel());
        assertEquals(0, new BigDecimal("0.42").compareTo(entity.getSavedAmount()));
        assertTrue(entity.getPriceSource().startsWith("enterprise-saving"));
        assertTrue(entity.getMetadata().contains("retryCount"));
    }

    @Test
    @DisplayName("开关关闭：五列与改前逐字段一致（null）")
    void disabledKeepsNull() {
        final TokenUsageService service = service(attributionService(false, null));
        service.doRecordTokenUsage(record(new SavingAttributionFacts("big-model", "cheap-model", true, 2)));
        final ArgumentCaptor<TokenUsageEntity> captor = ArgumentCaptor.forClass(TokenUsageEntity.class);
        verify(mockRepository(service)).save(captor.capture());
        final TokenUsageEntity entity = captor.getValue();
        assertNull(entity.getSavingApplied());
        assertNull(entity.getOriginalModel());
        assertNull(entity.getRoutedModel());
        assertNull(entity.getSavedAmount());
        assertNull(entity.getPriceSource());
    }

    @Test
    @DisplayName("无 SavingCalculator：事实字段照写，金额 null=待定价（不写 ¥0）")
    void noCalculatorLeavesAmountNull() {
        final TokenUsageService service = service(attributionService(true, null));
        service.doRecordTokenUsage(record(new SavingAttributionFacts("big-model", "cheap-model", true, 0)));
        final ArgumentCaptor<TokenUsageEntity> captor = ArgumentCaptor.forClass(TokenUsageEntity.class);
        verify(mockRepository(service)).save(captor.capture());
        final TokenUsageEntity entity = captor.getValue();
        assertTrue(entity.getSavingApplied());
        assertNull(entity.getSavedAmount());
        assertNull(entity.getPriceSource());
    }

    private static ServerHttpRequest requestWithAttributes() {
        final ServerHttpRequest request = mock(ServerHttpRequest.class);
        final Map<String, Object> attributes = new HashMap<>();
        lenient().when(request.getAttributes()).thenReturn(attributes);
        return request;
    }

    @Test
    @DisplayName("采集点判定：换模型/缓存命中为 true，显式指定模型为 false，重试次数可读")
    void factsDerivation() {
        final ServerHttpRequest changed = requestWithAttributes();
        changed.getAttributes().put(ServiceRequestHandler.DECLARED_MODEL_ATTRIBUTE, "big-model");
        changed.getAttributes().put(TokenUsageExtractor.GATEWAY_MODEL_REWRITE_ATTRIBUTE, "cheap-model");
        changed.getAttributes().put(BaseAdapter.S8_RETRY_COUNT_ATTRIBUTE, 2);
        final SavingAttributionFacts changedFacts =
                TokenUsageExtractor.attributionFacts(changed, "cheap-model", 0);
        assertTrue(changedFacts.savingApplied());
        assertEquals("big-model", changedFacts.originalModel());
        assertEquals(2, changedFacts.retryCount());

        final ServerHttpRequest explicit = requestWithAttributes();
        explicit.getAttributes().put(ServiceRequestHandler.DECLARED_MODEL_ATTRIBUTE, "same-model");
        assertFalse(TokenUsageExtractor.attributionFacts(explicit, "same-model", 0).savingApplied());
        assertFalse(TokenUsageExtractor.attributionFacts(explicit, "same-model-1017", 0).savingApplied(),
                "下游自报版本尾缀不算换模型（显式指定保护）");
        assertTrue(TokenUsageExtractor.attributionFacts(explicit, "same-model", 5).savingApplied(),
                "缓存命中是独立的节省杠杆");
    }
}
