/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;
import org.unreal.modelrouter.savings.config.SavingsConfigService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * H10 chargeback 出账（T4.12）——逐请求真实成本 + markup + 成本中心月结单.
 *
 * <p>对账口径（验收①）：chargeback 金额 = 账本成交价快照成本 × (1 + markup ratio)，
 * 不做二次取价（避免历史账单漂移，验收③价格表版本化后稳定）。markup 读 B 类
 * {@code chargeback.markup-ratio}（默认 0.10）。</p>
 *
 * <p>未分摊项（验收②）：成本中心为空的明细行按 apiKeyId/租户键单列，不遗漏、不并入
 * 某个桶。社区版无价（成本 null）时金额标"待定价"（未定价 ≠ ¥0）。</p>
 *
 * <p>本类只做导出数据组装（纯函数），落账/财务系统对接由企业与财务侧完成。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ChargebackExporter {

    /** 未分摊成本中心键。 */
    public static final String UNALLOCATED = "UNALLOCATED";

    private final SavingsConfigService configService;
    private final SavingsProperties properties;

    public ChargebackExporter(final SavingsConfigService configService,
                              final SavingsProperties properties) {
        this.configService = configService;
        this.properties = properties;
    }

    /** 逐请求明细行（成本由账本快照注入，null=未定价）。 */
    public record Line(String requestKey, String costCenter, String tenantId,
                       BigDecimal cost, long tokens) {
    }

    /** 月结单行。 */
    public record MonthlyEntry(String costCenter, long requests, long tokens,
                               BigDecimal cost, BigDecimal charged, String display) {
    }

    /**
     * 计算 chargeback 金额（纯函数）：cost × (1 + markup).
     *
     * @param cost        账本真实成本（null=未定价 → empty）
     * @param markupRatio markup 比例
     * @return 出账金额；未定价 empty（绝不 ¥0）
     */
    public static Optional<BigDecimal> charge(final BigDecimal cost, final BigDecimal markupRatio) {
        if (cost == null) {
            return Optional.empty();
        }
        final BigDecimal m = markupRatio == null ? BigDecimal.ZERO : markupRatio;
        return Optional.of(cost.multiply(BigDecimal.ONE.add(m))
                .setScale(4, RoundingMode.HALF_UP));
    }

    /** 带配置的出账金额。 */
    public Optional<BigDecimal> charge(final BigDecimal cost) {
        return charge(cost, configService.getBigDecimal(SavingsConfigKeys.CHARGEBACK_MARKUP_RATIO.fullKey()));
    }

    /**
     * 成本中心月结单聚合（纯函数；未分摊行按 costCenter=UNALLOCATED 单列）.
     *
     * @param lines 逐请求明细
     * @return 月结单（成本中心 → 汇总）
     */
    public List<MonthlyEntry> monthly(final List<Line> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        return monthly(lines, configService.getBigDecimal(SavingsConfigKeys.CHARGEBACK_MARKUP_RATIO.fullKey()));
    }

    /** 带显式 markup 的月结单（可单测锁定验收支精算）。 */
    public List<MonthlyEntry> monthly(final List<Line> lines, final BigDecimal markupRatio) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        final Map<String, Acc> acc = new LinkedHashMap<>();
        for (final Line line : lines) {
            final String center = line.costCenter() == null || line.costCenter().isBlank()
                    ? UNALLOCATED : line.costCenter();
            final Acc a = acc.computeIfAbsent(center, k -> new Acc());
            a.requests++;
            a.tokens += line.tokens();
            a.cost = a.cost.add(line.cost() == null ? BigDecimal.ZERO : line.cost());
            a.priced &= line.cost() != null;
        }
        final List<MonthlyEntry> out = new ArrayList<>();
        acc.forEach((center, a) -> {
            final BigDecimal charged = a.priced ? charge(a.cost, markupRatio).orElse(null) : null;
            final String display = charged == null ? ShowbackReport.PENDING_PRICING
                    : "¥" + charged.setScale(2, RoundingMode.HALF_UP).toPlainString();
            out.add(new MonthlyEntry(center, a.requests, a.tokens, a.cost, charged, display));
        });
        out.sort((x, y) -> x.costCenter().compareTo(y.costCenter()));
        return out;
    }

    /** 未分摊明细（验收②：按 key 列全，不遗漏）。 */
    public List<String> unallocatedKeys(final List<Line> lines) {
        if (lines == null) {
            return List.of();
        }
        return lines.stream()
                .filter(l -> l.costCenter() == null || l.costCenter().isBlank())
                .map(l -> l.requestKey() == null ? l.tenantId() : l.requestKey())
                .toList();
    }

    private static final class Acc {
        private long requests;
        private long tokens;
        private BigDecimal cost = BigDecimal.ZERO;
        private boolean priced = true;
    }
}
