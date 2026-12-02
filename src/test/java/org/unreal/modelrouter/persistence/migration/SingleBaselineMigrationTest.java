/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发布基线 V1 + 受控增量 V2/V3 守卫（2026-11-17 v0.1.0 发布后冻结 V1）。
 *
 * <p>发布前按零存量决策把旧 V2–V18 折叠进 V1；v0.1.0 已打 tag 发布，V1 从此冻结，
 * 任何后续 schema 变更都必须走增量脚本，不能再改 V1 或同步改哈希。</p>
 *
 * <p>发布后受控增量：V2（2026-11-18）把 {@code uk_config_data_key_version} 由
 * (config_key, version) 扩为 (config_key, version, tenant_id)；V3（2026-11-28）
 * 把 {@code security_audit.event_type} 白名单由 17 项扩为 19 项；V4（2026-12-02，P19）
 * 建 {@code config_version_counter} 计数器表、给熔断/限速两表加 {@code version} 列、存量初始化。
 * V1 哈希必须与 v0.1.0 发布标签一致；除此之外不得再出现 V5+ 增量脚本。</p>
 *
 * <p>默认扫描目录 {@code db/migration/{h2,postgres}} 各有 V1 + V2 + V3 + V4 四条，
 * 空库迁移历史为 {@code 1|SQL|true, 2|SQL|true, 3|SQL|true, 4|SQL|true}。</p>
 *
 * <p>本用例替代 B4 的 {@code FlywayMigrationTest}（后者专门验存量库 V1→V4，前提已不存在）。
 * 迁移结果与实体模型的逐项一致性另由 {@code H2BaselineMatchesEntityModelTest} 与 PG 启动期
 * {@code ddl-auto: validate} 守护。</p>
 *
 * @author Trunkline Team
 */
@DisplayName("Flyway 发布基线 V1 + 受控增量 V2/V3/V4")
class SingleBaselineMigrationTest {

    private static final String PARAMS = ";DB_CLOSE_DELAY=-1;MODE=MySQL;DATABASE_TO_UPPER=FALSE";
    private static final Pattern VERSION_PATTERN = Pattern.compile("V(\\d+)__");

    @Test
    @DisplayName("默认扫描目录只有 V1 + V2 + V3 + V4，其他增量与存量升级包均已移除")
    void onlyBaselineAndControlledIncrementsExist() throws IOException {
        for (String dialect : List.of("h2", "postgres")) {
            assertEquals(List.of(1, 2, 3, 4), migrationVersions(dialect),
                    dialect + " 路径应只有 V1__baseline.sql、V2__config_data_tenant_unique_key.sql、"
                            + "V3__audit_event_type_whitelist.sql 与 V4__p19_config_version.sql；"
                            + "V1 哈希须与 v0.1.0 发布标签一致，V2/V3/V4 是发布后受控增量，"
                            + "不得再新增其他增量脚本（若本地构建目录有残留旧脚本，请先清理 target/classes）");
            assertNull(getClass().getResource("/db/migration/" + dialect
                            + "/V4__split_model_price_to_quota.sql"),
                    "存量升级脚本不得进入默认扫描目录");
            assertNull(getClass().getResource("/db/stock-upgrade/" + dialect + "/V1__baseline.sql"),
                    "零存量决策后不应再有存量升级包");
            assertNull(getClass().getResource("/db/stock-upgrade/" + dialect
                            + "/V4__split_model_price_to_quota.sql"),
                    "零存量决策后不应再有存量升级包");
        }
    }

    @Test
    @DisplayName("空库顺序执行 V1+V2+V3+V4：快照列/过滤索引/model_quota/config_data 唯一键/审计白名单/版本计数器齐备")
    void freshInstallRunsV1V2V3AndV4() throws SQLException {
        final String url = "jdbc:h2:mem:single_baseline_" + System.nanoTime() + PARAMS;
        Flyway.configure()
                .dataSource(url, "sa", "")
                .locations("classpath:db/migration/h2")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();

        assertEquals(List.of("1|SQL|true", "2|SQL|true", "3|SQL|true", "4|SQL|true"), history(url),
                "发布基线 + 受控增量：Flyway 历史应顺序记录 V1、V2 与 V3 各一条");
        assertTrue(uniqueKeyContains(url, "UK_CONFIG_DATA_KEY_VERSION", "TENANT_ID"),
                "V2 必须把 tenant_id 纳入 config_data 唯一键");

        assertTrue(tableExists(url, "MODEL_QUOTA"), "开源额度表必须建在 V1 基线里");
        assertFalse(tableExists(url, "MODEL_PRICE"), "单价属商业能力，开源基线不得含 model_price");
        for (String column : List.of("PRICE_INPUT_SNAPSHOT", "PRICE_OUTPUT_SNAPSHOT",
                "PRICE_VERSION", "PRICE_MISSING")) {
            assertTrue(columnExists(url, "TOKEN_USAGE", column),
                    "成交价快照列 " + column + " 必须由 V1 直接建出（原 V3 已并入）");
        }
        assertTrue(indexExists(url, "IDX_CB_METRICS_ADJUSTMENT_APPLIED"),
                "#653 过滤索引必须由 V1 直接建出（原 V2 已并入）");
        assertTrue(enumContains(url, "PRICING_RULE_CHANGED")
                        && enumContains(url, "QUOTA_AMOUNT_CHANGED"),
                "V3 必须把计价/额度审计事件加入 security_audit.event_type 白名单");
        // V4（P19 方案 A）：计数器表 + 熔断/限速版本列
        assertTrue(tableExists(url, "CONFIG_VERSION_COUNTER"),
                "V4 必须建 config_version_counter 计数器表（版本分配与快照清理解耦）");
        assertTrue(columnExists(url, "INSTANCE_CIRCUIT_BREAKER", "VERSION")
                        && columnExists(url, "INSTANCE_RATE_LIMIT", "VERSION"),
                "V4 必须给熔断/限速两表加 version 列，否则无法纳入跨副本版本比较");
    }

    // ==================== helpers ====================

    private static List<Integer> migrationVersions(final String dialect) throws IOException {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/" + dialect + "/V*.sql");
        List<Integer> versions = new ArrayList<>();
        for (Resource resource : resources) {
            Matcher matcher = VERSION_PATTERN.matcher(String.valueOf(resource.getFilename()));
            if (matcher.find()) {
                versions.add(Integer.parseInt(matcher.group(1)));
            }
        }
        versions.sort(Integer::compareTo);
        return versions;
    }

    private static List<String> history(final String url) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT version || '|' || type || '|' "
                     + "|| lower(CAST(success AS VARCHAR)) FROM flyway_schema_history "
                     + "WHERE version IS NOT NULL ORDER BY installed_rank")) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private static boolean enumContains(final String url, final String value) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM INFORMATION_SCHEMA.ENUM_VALUES "
                             + "WHERE ENUM_IDENTIFIER = (SELECT CAST(DTD_IDENTIFIER AS INT) "
                             + "FROM INFORMATION_SCHEMA.COLUMNS "
                             + "WHERE TABLE_NAME = 'security_audit' AND COLUMN_NAME = 'event_type') "
                             + "AND VALUE_NAME = ?")) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private static long count(final String url, final String sql, final String... args)
            throws SQLException {
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             var prepared = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                prepared.setString(i + 1, args[i]);
            }
            try (ResultSet rs = prepared.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static boolean tableExists(final String url, final String table) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                + "WHERE UPPER(TABLE_SCHEMA) = 'PUBLIC' AND UPPER(TABLE_NAME) = ?", table) > 0;
    }

    private static boolean columnExists(final String url, final String table,
                                        final String column) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ?", table, column) > 0;
    }

    private static boolean indexExists(final String url, final String index) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES "
                + "WHERE UPPER(INDEX_NAME) = ?", index) > 0;
    }

    private static boolean uniqueKeyContains(final String url, final String constraint,
                                             final String column) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE "
                + "WHERE UPPER(TABLE_SCHEMA) = 'PUBLIC' AND UPPER(CONSTRAINT_NAME) = ? "
                + "AND UPPER(COLUMN_NAME) = ?", constraint, column) > 0;
    }
}
