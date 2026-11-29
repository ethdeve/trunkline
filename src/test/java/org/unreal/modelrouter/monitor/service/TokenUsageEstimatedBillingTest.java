/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.billing.price.CommunityPriceResolver;
import org.unreal.modelrouter.enterprise.spi.BillingProvider;
import org.unreal.modelrouter.monitor.dto.TokenUsageRecordDTO;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;

/**
 * 【P1-2 估算行不计费】issue #712 定案口径回归：估算仅配额兜底，不作对外计费依据。
 *
 * <p>响应缺 usage 时按文本估算 token 的行（阻塞路径与流式路径均带
 * {@code metadata {"estimated":true}} 标记）必须跳过计费上报，但落库照常；
 * 真实 usage 行不受影响照常计费。</p>
 *
 * @author Trunkline Team
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("估算行跳过计费上报（P1-2）")
class TokenUsageEstimatedBillingTest {

    @Mock
    private TokenUsageRepository repo;

    @Mock
    private BillingProvider billingProvider;

    private TokenUsageService service;

    @BeforeEach
    void setUp() {
        // 显式价格快照齐全，排除「未定价跳过」分支的干扰，专测 estimated 标记分支
        service = new TokenUsageService(repo, new CommunityPriceResolver(), billingProvider);
    }

    private static TokenUsageRecordDTO record(final String traceId, final String metadata) {
        return TokenUsageRecordDTO.builder()
                .traceId(traceId)
                .modelName("gpt-4o")
                .instanceName("gpt-4o")
                .userId("admin")
                .serviceType("chat")
                .promptTokens(500L)
                .completionTokens(500L)
                .totalTokens(1000L)
                .priceInputSnapshot(new BigDecimal("0.01"))
                .priceOutputSnapshot(new BigDecimal("0.02"))
                .metadata(metadata)
                .build();
    }

    @Test
    @DisplayName("估算行：落库照常，charge 零调用")
    void estimatedRowSkipsBilling() {
        service.recordTokenUsage(record("trace-est", "{\"estimated\":true}"));

        verify(repo).save(any());                       // 计量落库不受影响
        verify(billingProvider, never()).charge(any()); // 估算 token 绝不扣真钱
    }

    @Test
    @DisplayName("估算标记与兄弟键合并（cacheHitTokens/pricingDetail）后仍被识别")
    void estimatedFlagSurvivesMetadataMerge() {
        // recordTokenUsage 会把 cacheHitTokens 合并进 metadata（兄弟键），标记必须仍生效
        final TokenUsageRecordDTO merged = record("trace-merged", "{\"estimated\":true}");
        merged.setCacheHitTokens(128L);
        service.recordTokenUsage(merged);

        verify(repo).save(any());
        verify(billingProvider, never()).charge(any());
    }

    @Test
    @DisplayName("真实 usage 行（无标记）：照常计费")
    void realUsageStillBilled() {
        service.recordTokenUsage(record("trace-real", null));

        verify(billingProvider).charge(any());
    }

    @Test
    @DisplayName("metadata 非 JSON / 非 estimated：fail-soft 按非估算计费，不吞真实计费")
    void malformedMetadataFallsBackToBilling() {
        service.recordTokenUsage(record("trace-garbage", "not-json"));

        verify(billingProvider).charge(any());
    }

    @Test
    @DisplayName("isEstimatedMetadata 边界：null/空白/非对象/estimated=false → false")
    void isEstimatedMetadataBoundaries() {
        assertTrue(TokenUsageService.isEstimatedMetadata("{\"estimated\":true}"));
        assertTrue(TokenUsageService.isEstimatedMetadata("{\"estimated\":true,\"cacheHitTokens\":128}"));
        assertFalse(TokenUsageService.isEstimatedMetadata(null));
        assertFalse(TokenUsageService.isEstimatedMetadata("  "));
        assertFalse(TokenUsageService.isEstimatedMetadata("{\"estimated\":false}"));
        assertFalse(TokenUsageService.isEstimatedMetadata("[]"));
        assertFalse(TokenUsageService.isEstimatedMetadata("{\"other\":true}"));
        assertFalse(TokenUsageService.isEstimatedMetadata("garbage"));
    }
}
