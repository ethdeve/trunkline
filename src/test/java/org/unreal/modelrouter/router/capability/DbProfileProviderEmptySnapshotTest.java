/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.unreal.modelrouter.persistence.jpa.entity.ModelCapabilityProfileEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ModelCapabilityProfileRepository;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DB 画像快照竞态回归：空读不得计入有效快照，否则启动期补种前的一次空读
 * 会让首次访问在 TTL(30s) 内一直拿到空数据（种子明明已入库）。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DB 画像空快照竞态")
class DbProfileProviderEmptySnapshotTest {

    @Mock
    private ModelCapabilityProfileRepository repository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("空读后立即重读 DB：补种生效不等待 30s TTL")
    void emptyReadNotCachedThenSeedVisibleImmediately() {
        DbProfileProvider provider = new DbProfileProvider(repository, objectMapper);

        // 第 1 次：启动早期 DB 空，读到空快照
        when(repository.findAllByEnabledTrue()).thenReturn(List.of());
        assertEquals(0, provider.load().size(), "启动早期应读到空");

        // 第 2 次：种子补种完成，DB 已有 1 条 —— 应立即可见，不受 TTL 阻挡
        when(repository.findAllByEnabledTrue()).thenReturn(List.of(sampleEntity()));
        assertEquals(1, provider.load().size(), "补种后下一次 load 必须立即看到数据");

        verify(repository, times(2)).findAllByEnabledTrue();
    }

    @Test
    @DisplayName("非空结果仍按 TTL 缓存：TTL 内不重复查库")
    void nonEmptyResultStillCachedWithinTtl() {
        DbProfileProvider provider = new DbProfileProvider(repository, objectMapper);

        when(repository.findAllByEnabledTrue()).thenReturn(List.of(sampleEntity()));
        assertEquals(1, provider.load().size());
        assertEquals(1, provider.load().size(), "TTL 内应命中快照");

        verify(repository, times(1)).findAllByEnabledTrue();
    }

    /**
     * 回归：页面首开时 facets/list 并发 load。修复前二次检查复用块外读到的旧空引用，
     * 会把“另一线程刚写入数据 + 刚刷新 snapshotAt”误判为命中缓存，从而返回空列表。
     * 该测试精确制造该交错：T1 持锁并在 DB 读取处阻塞，T2 在块外读到空快照后等锁；
     * 放行 T1 后，T2 必须看到 DB 中的 2 条，而不是旧的空引用。
     */
    @Test
    @DisplayName("并发 load：后到线程不得返回块外读到的旧空快照（DCL 竞态）")
    void concurrentLoadMustNotReturnStaleEmptySnapshot() throws Exception {
        final DbProfileProvider provider = new DbProfileProvider(repository, objectMapper);
        final CountDownLatch t1InDb = new CountDownLatch(1);
        final CountDownLatch releaseT1 = new CountDownLatch(1);
        final AtomicReference<List<ModelCapabilityProfile>> t1Result = new AtomicReference<>();
        final AtomicReference<List<ModelCapabilityProfile>> t2Result = new AtomicReference<>();

        // 第一次 DB 读取阻塞，模拟 T1 持锁慢查；放行后返回 2 条。
        when(repository.findAllByEnabledTrue()).thenAnswer(inv -> {
            if (t1InDb.getCount() == 1) {
                t1InDb.countDown();
                releaseT1.await(5, TimeUnit.SECONDS);
            }
            return List.of(sampleEntity("gpt-4o"), sampleEntity("claude-3.5-sonnet"));
        });

        final Thread t1 = new Thread(() -> t1Result.set(provider.load()), "load-T1");
        final Thread t2 = new Thread(() -> t2Result.set(provider.load()), "load-T2");
        t1.start();
        assertTrue(t1InDb.await(5, TimeUnit.SECONDS), "T1 应进入 DB 读取并持锁");

        // T1 持锁阻塞期间启动 T2：T2 在块外读到初始空快照，然后阻塞在 synchronized 入口。
        t2.start();
        Thread.sleep(150);

        releaseT1.countDown();
        t1.join(5_000);
        t2.join(5_000);

        assertEquals(2, t1Result.get() == null ? 0 : t1Result.get().size(), "T1 应读到 2 条");
        assertEquals(2, t2Result.get() == null ? 0 : t2Result.get().size(),
                "T2 后到，不得返回块外读到的旧空引用，必须看到 DB 的 2 条");
    }

    private static ModelCapabilityProfileEntity sampleEntity() {
        return sampleEntity("gpt-4o");
    }

    private static ModelCapabilityProfileEntity sampleEntity(final String id) {
        ModelCapabilityProfileEntity e = new ModelCapabilityProfileEntity();
        e.setCanonicalId(id);
        e.setModelId(id);
        e.setVendor("openai");
        e.setServiceType("chat");
        e.setEnabled(true);
        return e;
    }
}
