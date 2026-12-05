package org.unreal.modelrouter.monitor.tracing.helper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ConsoleOperationNames 单元测试（P9-2）。
 *
 * @author Trunkline Team
 */
@DisplayName("ConsoleOperationNames 单元测试")
class ConsoleOperationNamesTest {

    @Test
    @DisplayName("实例更新映射为 config.instance.update")
    void resolve_shouldMapInstanceUpdate() {
        assertEquals("config.instance.update",
            ConsoleOperationNames.resolve("PUT", "/api/config/instance/chat/10"));
    }

    @Test
    @DisplayName("/admin 代理前缀与查询参数不影响映射")
    void resolve_shouldStripAdminPrefixAndQuery() {
        assertEquals("config.instance.update",
            ConsoleOperationNames.resolve("PUT", "/admin/api/config/instance/chat/10?source=ui"));
    }

    @Test
    @DisplayName("尾部动作优先于通用更新规则")
    void resolve_shouldPreferTailActionOverGenericUpdate() {
        assertEquals("apikey.rotate",
            ConsoleOperationNames.resolve("POST", "/api/auth/api-keys/abc/rotate"));
        assertEquals("apikey.quota.update",
            ConsoleOperationNames.resolve("PUT", "/api/auth/api-keys/abc/quota"));
    }

    @Test
    @DisplayName("读方法不映射")
    void resolve_shouldReturnNullForReadMethods() {
        assertNull(ConsoleOperationNames.resolve("GET", "/api/config/instance/chat/10"));
    }

    @Test
    @DisplayName("未登记端点回落 null")
    void resolve_shouldReturnNullForUnknownWrite() {
        assertNull(ConsoleOperationNames.resolve("POST", "/api/config/unknown/action"));
    }

    @Test
    @DisplayName("写方法判定")
    void isWriteMethod_shouldRecognizeWriteMethods() {
        assertTrue(ConsoleOperationNames.isWriteMethod("post"));
        assertTrue(ConsoleOperationNames.isWriteMethod("PATCH"));
        assertTrue(ConsoleOperationNames.isWriteMethod("DELETE"));
        assertFalse(ConsoleOperationNames.isWriteMethod("GET"));
        assertFalse(ConsoleOperationNames.isWriteMethod(null));
    }

    @Test
    @DisplayName("已登记操作名可被采样器识别")
    void isKnownOperation_shouldRecognizeRegisteredNames() {
        assertTrue(ConsoleOperationNames.isKnownOperation("config.instance.update"));
        assertTrue(ConsoleOperationNames.isKnownOperation("apikey.create"));
        assertFalse(ConsoleOperationNames.isKnownOperation("GET /api/v1/models"));
        assertFalse(ConsoleOperationNames.isKnownOperation(null));
    }
}
