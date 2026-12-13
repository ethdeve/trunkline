package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.savings.config.SavingsConfigService;
import org.unreal.modelrouter.savings.config.SavingsRuntimeOverride;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * T3.3 H6 Batch 引导测试（验收①②③）.
 */
@DisplayName("T3.3 Batch 引导测试")
class BatchSubmissionServiceTest {

    private SavingsProperties props;
    private BatchSubmissionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        props = new SavingsProperties();
        final ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> noRedis =
                mock(ObjectProvider.class);
        lenient().when(noRedis.getIfAvailable()).thenReturn(null);
        final SavingsConfigService config = new SavingsConfigService(props,
                new SavingsRuntimeOverride(), noRedis, 1, false);
        service = new BatchSubmissionService(config, props);
    }

    private static List<Object> items(final int n) {
        final List<Object> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            list.add("item-" + i);
        }
        return list;
    }

    @Test
    @DisplayName("验收①：单批 >20 拒绝，≤20 接受")
    void batchSizeLimit() {
        props.setBatchEnabled(true);
        assertFalse(service.submit(items(21), "t1").accepted());
        assertEquals("TOO_MANY_ITEMS", service.submit(items(21), "t1").reason());
        assertTrue(service.submit(items(20), "t1").accepted());
        assertTrue(BatchSubmissionService.exceedsLimit(21, 20));
        assertFalse(BatchSubmissionService.exceedsLimit(20, 20));
    }

    @Test
    @DisplayName("验收②：合法提交 202 + TaskId，状态可查")
    void submitReturnsTaskId() {
        props.setBatchEnabled(true);
        final BatchSubmissionService.Submission result = service.submit(items(5), "task-a");
        assertTrue(result.accepted());
        assertNotNull(result.task().taskId());
        assertEquals(5, result.task().itemCount());
        assertEquals(BatchSubmissionService.Status.ACCEPTED, result.task().status());
        assertNotNull(service.get(result.task().taskId()));
        assertNull(service.get("non-existent"));
    }

    @Test
    @DisplayName("验收③：status 更新轨迹")
    void statusTransitions() {
        props.setBatchEnabled(true);
        final BatchSubmissionService.BatchTask task = service.submit(items(3), "task-a").task();
        service.updateStatus(task.taskId(), BatchSubmissionService.Status.RUNNING, null);
        assertEquals(BatchSubmissionService.Status.RUNNING, service.get(task.taskId()).status());
        service.updateStatus(task.taskId(), BatchSubmissionService.Status.COMPLETED, "s3://result");
        assertEquals(BatchSubmissionService.Status.COMPLETED, service.get(task.taskId()).status());
        assertEquals("s3://result", service.get(task.taskId()).resultRef());
    }

    @Test
    @DisplayName("开关关闭 / 空批拒绝")
    void disabledAndEmptyRejected() {
        assertFalse(service.submit(items(5), "t1").accepted(), "开关关闭不接单");
        assertEquals("BATCH_DISABLED", service.submit(items(5), "t1").reason());
        props.setBatchEnabled(true);
        assertEquals("EMPTY_BATCH", service.submit(List.of(), "t1").reason());
    }
}
