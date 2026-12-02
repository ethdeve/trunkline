package org.unreal.modelrouter.persistence.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P19 版本分配器（方案 A）真库测试：验证事务内原子递增 + 并发不撞号。
 *
 * <p>不依赖 Spring 上下文：独立 H2 内存库执行 V4 计数器表 DDL，JdbcTemplate + TransactionTemplate
 * 真实驱动 16 线程并发分配，断言版本号集合恰为 1..16（单调、无重复、无遗漏）。</p>
 */
@DisplayName("P19 ConfigVersionAllocator 计数器原子分配")
class ConfigVersionAllocatorTest {

    private static final String JDBC_URL =
            "jdbc:h2:mem:p19_allocator_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;MODE=MySQL;DATABASE_TO_UPPER=FALSE";

    private JdbcTemplate jdbcTemplate;
    private ConfigVersionAllocator allocator;
    private TransactionTemplate txTemplate;

    @BeforeEach
    void setUp() {
        final DriverManagerDataSource ds = new DriverManagerDataSource(JDBC_URL, "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        jdbcTemplate = new JdbcTemplate(ds);
        jdbcTemplate.execute("create table config_version_counter ("
                + "config_key varchar(255) not null, last_version bigint not null, "
                + "primary key (config_key))");
        allocator = new ConfigVersionAllocator(jdbcTemplate);
        final PlatformTransactionManager tm = new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
        txTemplate = new TransactionTemplate(tm);
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.execute("drop table config_version_counter");
    }

    @Test
    @DisplayName("ALLOC-1: 同 key 连续分配单调递增 1,2,3")
    void allocatesMonotonically() {
        assertEquals(1, inTx(() -> allocator.allocate("trunkline-config")));
        assertEquals(2, inTx(() -> allocator.allocate("trunkline-config")));
        assertEquals(3, inTx(() -> allocator.allocate("trunkline-config")));
        assertEquals(3, allocator.currentVersion("trunkline-config"));
    }

    @Test
    @DisplayName("ALLOC-2: 不同 key 版本线独立")
    void independentKeys() {
        assertEquals(1, inTx(() -> allocator.allocate("key-a")));
        assertEquals(1, inTx(() -> allocator.allocate("key-b")));
        assertEquals(2, inTx(() -> allocator.allocate("key-a")));
    }

    @Test
    @DisplayName("ALLOC-3: 16 线程并发分配同 key 得 1..16 无重复无遗漏（验收 #3 机制保证）")
    void concurrentAllocatesAreUniqueAndContiguous() throws Exception {
        final int threads = 16;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final ConcurrentLinkedQueue<Integer> versions = new ConcurrentLinkedQueue<>();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    versions.add(inTx(() -> allocator.allocate("security.api-keys")));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "并发分配应在 30s 内完成");

        final List<Integer> sorted = versions.stream().sorted().toList();
        assertEquals(threads, sorted.size(), "每次分配都必须成功返回");
        for (int i = 0; i < threads; i++) {
            assertEquals(i + 1, sorted.get(i), "版本号必须恰为 1..N，无重复无跳号");
        }
    }

    private int inTx(final java.util.function.Supplier<Integer> action) {
        return txTemplate.execute(status -> action.get());
    }
}
