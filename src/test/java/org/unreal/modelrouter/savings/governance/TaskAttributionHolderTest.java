/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T0.1 任务归因上下文持有器单测。
 *
 * @author Trunkline Team
 */
@DisplayName("T0.1 任务归因上下文持有器")
class TaskAttributionHolderTest {

    @AfterEach
    void cleanUp() {
        TaskAttributionHolder.remove();
    }

    @Test
    @DisplayName("无绑定时恒 empty，四字段全 null")
    void emptyWhenUnset() {
        final TaskAttributionContext c = TaskAttributionHolder.getOrEmpty();
        assertTrue(c.isEmpty());
        assertFalse(TaskAttributionHolder.hasAttribution());
        assertNull(c.taskId());
    }

    @Test
    @DisplayName("注入四标签后可读，remove 后 ThreadLocal 无残留（验收③）")
    void setGetAndRemove() throws Exception {
        TaskAttributionHolder.set(new TaskAttributionContext("t-1", "sales", "chat", "cc-01"));
        final TaskAttributionContext c = TaskAttributionHolder.getOrEmpty();
        assertEquals("t-1", c.taskId());
        assertEquals("sales", c.businessLine());
        assertEquals("chat", c.feature());
        assertEquals("cc-01", c.costCenter());
        assertTrue(TaskAttributionHolder.hasAttribution());

        TaskAttributionHolder.remove();
        final Field f = TaskAttributionHolder.class.getDeclaredField("HOLDER");
        f.setAccessible(true);
        final ThreadLocal<?> tl = (ThreadLocal<?>) f.get(null);
        assertNull(tl.get(), "remove 后 ThreadLocal 必须无残留，防线程池串标签");
    }

    @Test
    @DisplayName("appendToMetadata 仅追加非空标签且不覆盖同名键")
    void appendToMetadata() {
        TaskAttributionHolder.set(new TaskAttributionContext("t-2", "sales", null, "cc-02"));
        final Map<String, Object> meta = new HashMap<>();
        meta.put("taskId", "existing");
        TaskAttributionHolder.appendToMetadata(meta);

        assertEquals("existing", meta.get("taskId"), "不覆盖已有键");
        assertEquals("sales", meta.get("businessLine"));
        assertEquals("cc-02", meta.get("costCenter"));
        assertFalse(meta.containsKey("feature"), "空标签不写入");
        assertFalse(meta.containsKey("costCenterX"));
    }

    @Test
    @DisplayName("set(null) 等价于 remove")
    void setNullRemoves() {
        TaskAttributionHolder.set(new TaskAttributionContext("t", "b", "f", "c"));
        TaskAttributionHolder.set(null);
        assertFalse(TaskAttributionHolder.hasAttribution());
    }
}
