package org.unreal.modelrouter.persistence.store;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * P19 版本分配器（方案 A，v1.5 拍板）：版本号从 {@code config_version_counter} 计数器表
 * 在事务内原子递增获取，不再取 {@code max(存活快照)}。
 *
 * <p><b>为什么不用快照 max+1</b>：快照清理（#11）会删除旧版本行、并发写入会撞同号，
 * 而 {@code saveConfigVersion} 撞号幂等跳过（JpaStoreManager:160-164，静默）——版本线会卡死，
 * 表现为「改了不生效」。计数器与快照存活完全解耦，机制保证单调。</p>
 *
 * <p><b>方言兼容</b>：H2（MODE=MySQL）与 PostgreSQL 均支持 {@code SELECT ... FOR UPDATE}，
 * 故用「行锁读 → UPDATE → 无行则 INSERT → 冲突重试」四步，全程要求调用方事务
 * （{@code @Transactional(MANDATORY)}），保证计数器递增与快照写入原子同事务。
 * 未走方案 A 的 PostgreSQL 优化（UPDATE...RETURNING 单次往返）换取方言一致。</p>
 *
 * @author Trunkline Team
 */
@Component
public class ConfigVersionAllocator {

    private static final Logger log = LoggerFactory.getLogger(ConfigVersionAllocator.class);

    private final JdbcTemplate jdbcTemplate;

    public ConfigVersionAllocator(final JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 分配下一个版本号（调用方事务内原子递增）。
     *
     * @param configKey store key
     * @return 新版本号（≥1）
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int allocate(final String configKey) {
        for (int attempt = 0; attempt < 2; attempt++) {
            // 1) 行锁读：同 key 的并发分配在此串行化（PG/H2 均支持 FOR UPDATE）
            final List<Long> locked = jdbcTemplate.queryForList(
                    "SELECT last_version FROM config_version_counter WHERE config_key = ? FOR UPDATE",
                    Long.class, configKey);
            if (!locked.isEmpty()) {
                final int next = locked.get(0).intValue() + 1;
                jdbcTemplate.update(
                        "UPDATE config_version_counter SET last_version = ? WHERE config_key = ?",
                        next, configKey);
                return next;
            }

            // 2) 计数器行不存在（全新 key / 存量升级快照为空）：从 1 起步插入。
            //    主键冲突说明并发线程刚插入，下一轮 FOR UPDATE 会读到行再递增。
            try {
                jdbcTemplate.update(
                        "INSERT INTO config_version_counter (config_key, last_version) VALUES (?, 1)",
                        configKey);
                return 1;
            } catch (final DuplicateKeyException e) {
                log.debug("版本计数器并发初始化冲突，重试行锁递增: key={}", configKey);
            }
        }
        throw new IllegalStateException("版本计数器并发分配失败: key=" + configKey);
    }

    /**
     * 读取当前已分配版本（供同步服务比较，0 表示尚未分配；无锁快照读）。
     */
    public int currentVersion(final String configKey) {
        final List<Long> rows = jdbcTemplate.queryForList(
                "SELECT last_version FROM config_version_counter WHERE config_key = ?",
                Long.class, configKey);
        return rows.isEmpty() ? 0 : rows.get(0).intValue();
    }
}
