/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.jpa;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.unreal.modelrouter.persistence.jpa.entity.TokenUsageEntity;
import org.unreal.modelrouter.persistence.jpa.repository.TokenUsageRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 总览 Token 卡金额查询（{@code sumPricedAmountByTimeRange}）真实 H2 集成测试。
 *
 * <p>验证金额公式 {@code Σ(prompt×输入价 + completion×输出价)/1000} 在 JPQL 下正确，
 * 且未定价行（priceMissing=true / 快照不全）不计入金额与笔数（O2 未定价 ≠ ¥0）。</p>
 *
 * @author Trunkline Team
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@DisplayName("总览金额汇总查询集成测试")
class TokenUsagePricedAmountIntegrationTest {

    @Autowired
    private TokenUsageRepository repository;

    private TokenUsageEntity usage(final String traceId, final long prompt, final long completion,
                                    final BigDecimal priceIn, final BigDecimal priceOut,
                                    final Boolean priceMissing, final LocalDateTime occurredAt) {
        final TokenUsageEntity e = new TokenUsageEntity();
        e.setTraceId(traceId);
        e.setServiceType("CHAT");
        e.setModelName("gpt-4");
        e.setInstanceName("gpt-4");
        e.setPromptTokens(prompt);
        e.setCompletionTokens(completion);
        e.setTotalTokens(prompt + completion);
        e.setIsSuccess(true);
        e.setResponseTimeMs(100L);
        e.setPriceInputSnapshot(priceIn);
        e.setPriceOutputSnapshot(priceOut);
        e.setPriceMissing(priceMissing);
        e.setOccurredAt(occurredAt);
        return e;
    }

    @Test
    @DisplayName("已定价行按快照价汇总金额，未定价行不计入（金额与笔数）")
    void sumsOnlyPricedRows() {
        final LocalDateTime in = LocalDateTime.of(2026, 12, 1, 0, 0);
        final LocalDateTime out = LocalDateTime.of(2027, 1, 1, 0, 0);
        final LocalDateTime at = LocalDateTime.of(2026, 12, 15, 10, 0);

        // 行1：输入价 1.5 / 千 token，输出价 3.0 / 千 token → (1000*1.5 + 500*3.0)/1000 = 3.00
        repository.saveAndFlush(usage("p-1", 1000L, 500L,
                new BigDecimal("1.5"), new BigDecimal("3.0"), false, at));
        // 行2：输入价 2.0 / 输出 4.0 → (2000*2.0 + 1000*4.0)/1000 = 8.00
        repository.saveAndFlush(usage("p-2", 2000L, 1000L,
                new BigDecimal("2.0"), new BigDecimal("4.0"), false, at));
        // 行3：未定价（priceMissing=true）→ 不计入
        repository.saveAndFlush(usage("u-1", 9999L, 9999L,
                new BigDecimal("9.9"), new BigDecimal("9.9"), true, at));
        // 行4：快照不全（输出价为 null）→ 不计入
        repository.saveAndFlush(usage("u-2", 8888L, 8888L,
                new BigDecimal("8.8"), null, false, at));

        final List<Object[]> rows = repository.sumPricedAmountByTimeRange(in, out);

        assertEquals(1, rows.size());
        final Object[] row = rows.get(0);
        assertEquals(0, new BigDecimal(row[0].toString()).compareTo(new BigDecimal("11.00")),
                "金额应为 3.00 + 8.00 = 11.00，未定价/快照不全行不计入");
        assertEquals(2L, ((Number) row[1]).longValue(),
                "已定价笔数应为 2（排除未定价与快照不全行）");
    }

    @Test
    @DisplayName("无已定价用量时金额与笔数均为 0")
    void zeroWhenNoPricedRows() {
        final LocalDateTime in = LocalDateTime.of(2026, 12, 1, 0, 0);
        final LocalDateTime out = LocalDateTime.of(2027, 1, 1, 0, 0);

        repository.saveAndFlush(usage("u-only", 100L, 50L,
                null, null, true, LocalDateTime.of(2026, 12, 15, 10, 0)));

        final List<Object[]> rows = repository.sumPricedAmountByTimeRange(in, out);

        assertEquals(1, rows.size());
        final Object[] row = rows.get(0);
        assertEquals(0, new BigDecimal(row[0].toString()).compareTo(BigDecimal.ZERO));
        assertEquals(0L, ((Number) row[1]).longValue());
    }

    // ========== 平台总览费用视图：按维度分组的快照金额 ==========

    private TokenUsageEntity dimensionUsage(final String traceId, final String model,
                                             final String serviceType, final String user,
                                             final String apiKey, final String date,
                                             final long prompt, final long completion,
                                             final BigDecimal priceIn, final BigDecimal priceOut,
                                             final Boolean priceMissing) {
        final TokenUsageEntity e = usage(traceId, prompt, completion, priceIn, priceOut, priceMissing,
                LocalDateTime.of(2026, 12, 15, 10, 0));
        e.setModelName(model);
        e.setServiceType(serviceType);
        e.setUserId(user);
        e.setApiKeyId(apiKey);
        e.setUsageDate(date);
        return e;
    }

    @Test
    @DisplayName("按模型/用途/用户/日期分组的金额：仅已定价行计入，未定价分组金额返回 NULL")
    void groupedCostByDimensions() {
        final LocalDateTime in = LocalDateTime.of(2026, 12, 1, 0, 0);
        final LocalDateTime out = LocalDateTime.of(2027, 1, 1, 0, 0);
        // GPT-4 已定价：1000*1 + 100*2 = 1.20；同模型未定价行不计入
        repository.saveAndFlush(dimensionUsage("g1", "gpt-4", "CHAT", "u1", "k1", "2026-12-15",
                1000L, 100L, BigDecimal.ONE, new BigDecimal("2"), false));
        repository.saveAndFlush(dimensionUsage("g2", "gpt-4", "CHAT", "u1", "k1", "2026-12-15",
                9999L, 9999L, new BigDecimal("9"), new BigDecimal("9"), true));
        // Claude 已定价：1000*0.5 + 0 = 0.50
        repository.saveAndFlush(dimensionUsage("g3", "claude", "EMBED", "u2", "k2", "2026-12-16",
                1000L, 0L, new BigDecimal("0.5"), BigDecimal.ONE, false));

        // 模型维度
        final List<Object[]> byModel = repository.sumPricedAmountByModel(in, out);
        assertEquals(2, byModel.size());
        assertEquals(0, new BigDecimal(costOf(byModel, "gpt-4")).compareTo(new BigDecimal("1.20")));
        assertEquals(0, new BigDecimal(costOf(byModel, "claude")).compareTo(new BigDecimal("0.50")));

        // 用途维度
        final List<Object[]> byType = repository.sumPricedAmountByServiceType(in, out);
        assertEquals(0, new BigDecimal(costOf(byType, "CHAT")).compareTo(new BigDecimal("1.20")));
        assertEquals(0, new BigDecimal(costOf(byType, "EMBED")).compareTo(new BigDecimal("0.50")));

        // 用户维度
        final List<Object[]> byUser = repository.sumPricedAmountByUser(in, out);
        assertEquals(0, new BigDecimal(costOf(byUser, "u1")).compareTo(new BigDecimal("1.20")));
        assertEquals(0, new BigDecimal(costOf(byUser, "u2")).compareTo(new BigDecimal("0.50")));

        // 日期维度
        final List<Object[]> byDay = repository.sumPricedAmountByDay(in, out);
        assertEquals(0, new BigDecimal(costOf(byDay, "2026-12-15")).compareTo(new BigDecimal("1.20")));
        assertEquals(0, new BigDecimal(costOf(byDay, "2026-12-16")).compareTo(new BigDecimal("0.50")));
    }

    @Test
    @DisplayName("某分组全为未定价行时金额列为 NULL（未定价≠¥0）")
    void unpricedGroupCostIsNull() {
        final LocalDateTime in = LocalDateTime.of(2026, 12, 1, 0, 0);
        final LocalDateTime out = LocalDateTime.of(2027, 1, 1, 0, 0);
        repository.saveAndFlush(dimensionUsage("un", "unpriced-model", "CHAT", "u3", "k3", "2026-12-15",
                500L, 50L, BigDecimal.ONE, BigDecimal.ONE, true));

        final List<Object[]> byModel = repository.sumPricedAmountByModel(in, out);
        assertEquals(1, byModel.size());
        assertNull(byModel.get(0)[1], "全未定价分组金额应为 NULL，前端据此隐藏金额");
    }

    @Test
    @DisplayName("按 API Key + 时间窗口汇总金额（配额预测已用金额），仅已定价行计入")
    void costByApiKeyAndTimeRange() {
        final LocalDateTime in = LocalDateTime.of(2026, 12, 15, 0, 0);
        final LocalDateTime out = LocalDateTime.of(2026, 12, 16, 0, 0);
        repository.saveAndFlush(dimensionUsage("k1-a", "gpt-4", "CHAT", "u1", "key-A", "2026-12-15",
                1000L, 100L, BigDecimal.ONE, new BigDecimal("2"), false)); // 1.20
        repository.saveAndFlush(dimensionUsage("k1-b", "gpt-4", "CHAT", "u1", "key-A", "2026-12-15",
                2000L, 0L, BigDecimal.ONE, new BigDecimal("2"), false));   // 2.00
        repository.saveAndFlush(dimensionUsage("kb", "gpt-4", "CHAT", "u2", "key-B", "2026-12-15",
                9999L, 9999L, BigDecimal.ONE, new BigDecimal("2"), false)); // 不属于 key-A

        final List<Object[]> rows = repository.sumPricedAmountByApiKeyAndTimeRange("key-A", in, out);
        assertEquals(1, rows.size());
        assertEquals(0, new BigDecimal(rows.get(0)[0].toString()).compareTo(new BigDecimal("3.20")));
        assertEquals(2L, ((Number) rows.get(0)[1]).longValue());
    }

    /** 从 [groupKey, cost] 行集中取指定分组的金额字符串。 */
    private String costOf(final List<Object[]> rows, final String groupKey) {
        for (Object[] row : rows) {
            if (groupKey.equals(String.valueOf(row[0]))) {
                return row[1] == null ? null : row[1].toString();
            }
        }
        return null;
    }
}
