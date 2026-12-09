/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.quota;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配额账本「分组桶 / 模型桶」租户隔离漏洞修复测试。
 *
 * <p><b>漏洞背景</b>：池名是租户内唯一、跨租户可重名（{@code PoolSelector.poolsByTenant}），
 * 但修复前 {@code ofGroup} / {@code ofGroupAndModel} / {@code ofModel} 三个工厂把 tenantId
 * 折叠为 default 哨兵。A/B 两租户各建同名池 {@code gpt-4} 时，账本唯一键
 * {@code (tenant_id, ..., group_id, ...)} 前两项完全相同 → 写进同一行串号；行级过滤开启后
 * 非 default 租户读不到 default 行 → 用量归零。</p>
 *
 * <p><b>修复口径</b>：三工厂加显式租户重载（旧签名保留转发 default）；写入侧传已解析租户；
 * 读取侧 matchesScope 与两个分组口径 lambda 按租户过滤，default 视为通配兼容存量；reset 按租户清理。</p>
 *
 * @author Trunkline Team
 */
@DisplayName("QuotaLedgerService 分组桶租户隔离测试")
class QuotaLedgerTenantIsolationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 9, 10, 15, 0);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String POOL = "gpt-4";
    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    private InMemoryQuotaLedgerRepository repository;
    private QuotaProperties properties;

    @BeforeEach
    void setUp() {
        repository = InMemoryQuotaLedgerRepository.create();
        properties = new QuotaProperties();
        properties.setEnabled(true);
    }

    private QuotaLedgerService service() {
        return new QuotaLedgerService(repository.proxy(), properties,
                Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE));
    }

    @Test
    @DisplayName("工厂显式租户重载：打租户标；旧签名仍折叠为 default")
    void factories_shouldTagTenantAndKeepLegacyDefault() {
        assertEquals(TENANT_A, QuotaDimension.ofGroup(POOL, TENANT_A).tenantId());
        assertEquals(TENANT_A, QuotaDimension.ofGroupAndModel(POOL, "i-1", TENANT_A).tenantId());
        assertEquals(TENANT_A, QuotaDimension.ofModel("i-1", TENANT_A).tenantId());

        assertEquals(POOL, QuotaDimension.ofGroup(POOL, TENANT_A).groupId());
        assertEquals("i-1", QuotaDimension.ofGroupAndModel(POOL, "i-1", TENANT_A).model());
        assertEquals("i-1", QuotaDimension.ofModel("i-1", TENANT_A).model());

        // 旧签名行为逐字不变：租户仍是 default
        assertEquals(QuotaDimension.TENANT_SENTINEL, QuotaDimension.ofGroup(POOL).tenantId());
        assertEquals(QuotaDimension.TENANT_SENTINEL, QuotaDimension.ofGroupAndModel(POOL, "i-1").tenantId());
        assertEquals(QuotaDimension.TENANT_SENTINEL, QuotaDimension.ofModel("i-1").tenantId());
        // null / 空串归一为 default
        assertEquals(QuotaDimension.TENANT_SENTINEL, QuotaDimension.ofGroup(POOL, null).tenantId());
        assertEquals(QuotaDimension.TENANT_SENTINEL, QuotaDimension.ofGroup(POOL, "").tenantId());
    }

    @Test
    @DisplayName("两租户同名池写出两条独立账本行：各自 tenantId 不同")
    void twoTenantsSamePool_shouldProduceTwoDimensions() {
        final QuotaDimension a = QuotaDimension.ofGroup(POOL, TENANT_A);
        final QuotaDimension b = QuotaDimension.ofGroup(POOL, TENANT_B);

        // 唯一键维度不同 → equals/hashCode 不同 → 账本不会写进同一行
        assertTrue(!a.equals(b), "A/B 同名池维度必须不同，否则账本串号");
        assertTrue(a.hashCode() != b.hashCode() || !a.equals(b));
    }

    @Test
    @DisplayName("按租户查询隔离：A 只见 A 的分组用量，B 只见 B 的")
    void aggregate_shouldIsolateByTenant() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);

        // A 租户同名池：3 次 / 300；B 租户同名池：7 次 / 700
        repository.seedWithGroupAndTenant(TENANT_A, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 3L, 300L);
        repository.seedWithGroupAndTenant(TENANT_B, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 7L, 700L);

        final List<QuotaUsage> aUsage = service.usageByGroupAggregate(POOL, TENANT_A);
        final List<QuotaUsage> bUsage = service.usageByGroupAggregate(POOL, TENANT_B);

        assertEquals(1, aUsage.size());
        assertEquals(3L, aUsage.get(0).requestCount(), "A 只读自己的 3 次");
        assertEquals(TENANT_A, aUsage.get(0).dimension().tenantId());
        assertEquals(1, bUsage.size());
        assertEquals(7L, bUsage.get(0).requestCount(), "B 只读自己的 7 次");
        assertEquals(TENANT_B, bUsage.get(0).dimension().tenantId());
    }

    @Test
    @DisplayName("default 通配兼容存量：default scope 可见存量行，非 default scope 不可见")
    void defaultScope_shouldMatchLegacyRowsButNotLeakToTenantScopes() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);

        // 存量行：租户全是 default（修复前落库口径）
        repository.seedWithGroupAndTenant(QuotaDimension.TENANT_SENTINEL, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 5L, 500L);

        // default 通配：单租户 / 旧调用点应可见存量行
        final List<QuotaUsage> legacy = service.usageByGroupAggregate(POOL);
        assertEquals(1, legacy.size(), "default scope 必须能读到存量 default 行（否则读数归零）");
        assertEquals(5L, legacy.get(0).requestCount());

        // 非 default 租户：精确匹配，不应读到存量 default 行
        final List<QuotaUsage> tenantA = service.usageByGroupAggregate(POOL, TENANT_A);
        assertTrue(tenantA.isEmpty(), "tenant-a 不应读到存量 default 行（待其自然过期）");
    }

    @Test
    @DisplayName("usageByDimension 带租户 scope：matchesScope 精确过滤，不匹配返回空")
    void usageByDimension_shouldFilterByTenant() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);

        repository.seedWithGroupAndTenant(TENANT_A, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 3L, 300L);
        repository.seedWithGroupAndTenant(TENANT_B, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 7L, 700L);

        final List<QuotaUsage> a = service.usageByDimension(QuotaDimension.ofGroup(POOL, TENANT_A));
        assertEquals(1, a.size(), "matchesScope 必须按 scope.tenantId 精确过滤");
        assertEquals(3L, a.get(0).requestCount());
        assertEquals(TENANT_A, a.get(0).dimension().tenantId());
    }

    @Test
    @DisplayName("组内明细按租户隔离：A 的成员桶不带到 B 的明细")
    void members_shouldIsolateByTenant() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);

        repository.seedWithGroupAndTenant(TENANT_A, POOL, "", "", "", "i-1",
                QuotaWindow.DAY.name(), dayStart, 2L, 200L);
        repository.seedWithGroupAndTenant(TENANT_B, POOL, "", "", "", "i-2",
                QuotaWindow.DAY.name(), dayStart, 4L, 400L);

        final List<QuotaUsage> a = service.usageByGroupMembers(POOL, TENANT_A);
        final List<QuotaUsage> b = service.usageByGroupMembers(POOL, TENANT_B);

        assertEquals(1, a.size());
        assertEquals("i-1", a.get(0).dimension().model());
        assertEquals(1, b.size());
        assertEquals("i-2", b.get(0).dimension().model());
    }

    @Test
    @DisplayName("reset 按租户隔离：重置 A 的同名池不清除 B 的计数")
    void reset_shouldIsolateByTenant() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);

        repository.seedWithGroupAndTenant(TENANT_A, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 3L, 300L);
        repository.seedWithGroupAndTenant(TENANT_B, POOL, "", "", "", "",
                QuotaWindow.DAY.name(), dayStart, 7L, 700L);

        final int cleared = service.resetByDimension(QuotaDimension.ofGroup(POOL, TENANT_A));
        assertEquals(1, cleared, "只应清除 A 租户的一条账本行");

        assertTrue(service.usageByGroupAggregate(POOL, TENANT_A).isEmpty(), "A 的计数已重置");
        assertEquals(1, service.usageByGroupAggregate(POOL, TENANT_B).size(), "B 的计数必须保留");
        assertEquals(7L, service.usageByGroupAggregate(POOL, TENANT_B).get(0).requestCount());
    }

    @Test
    @DisplayName("模型桶 reset 按租户隔离：重置 A 的同名模型不清除 B 的计数")
    void resetByModel_shouldIsolateByTenant() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);
        final String model = "i-shared";

        repository.seedWithGroupAndTenant(TENANT_A, "", "", "", "", model,
                QuotaWindow.DAY.name(), dayStart, 3L, 300L);
        repository.seedWithGroupAndTenant(TENANT_B, "", "", "", "", model,
                QuotaWindow.DAY.name(), dayStart, 7L, 700L);

        final int cleared = service.resetByDimension(QuotaDimension.ofModel(model, TENANT_A));
        assertEquals(1, cleared, "只应清除 A 租户的一条模型账本行");

        assertTrue(service.usageByDimension(QuotaDimension.ofModel(model, TENANT_A)).isEmpty(),
                "A 的模型桶计数已重置");
        assertEquals(1, service.usageByDimension(QuotaDimension.ofModel(model, TENANT_B)).size(),
                "B 的同名模型桶计数必须保留");
    }

    @Test
    @DisplayName("模型桶 reset 的 default 通配：兼容存量，一次清全部租户同名模型行")
    void resetByModel_defaultScope_shouldClearLegacyRows() {
        final QuotaLedgerService service = service();
        final LocalDateTime dayStart = QuotaWindow.DAY.windowStart(NOW);
        final String model = "i-legacy";

        repository.seedWithGroupAndTenant(QuotaDimension.TENANT_SENTINEL, "", "", "", "", model,
                QuotaWindow.DAY.name(), dayStart, 5L, 500L);
        repository.seedWithGroupAndTenant(TENANT_A, "", "", "", "", model,
                QuotaWindow.DAY.name(), dayStart, 3L, 300L);

        final int cleared = service.resetByDimension(QuotaDimension.ofModel(model));
        assertEquals(2, cleared, "default scope 不过滤租户，存量行与 A 租户行一起清");
        assertTrue(service.usageByDimension(QuotaDimension.ofModel(model)).isEmpty());
    }
}
