package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.config.core.SavingsProperties;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T4.7 H8 降级透明通知测试（验收①②③）.
 */
@DisplayName("T4.7 降级透明通知测试")
class DowngradeNoticeServiceTest {

    private static DowngradeNoticeService service(final boolean enabled) {
        final SavingsProperties props = new SavingsProperties();
        props.setDowngradeNoticeEnabled(enabled);
        return new DowngradeNoticeService(props);
    }

    @Test
    @DisplayName("验收①：每次降档四字段完整 trace")
    void fourFieldTrace() {
        final DowngradeNoticeService.Notice notice = service(true)
                .notice("gpt-4o", "gpt-4o-mini", "S4_ALLOW", true).orElseThrow();
        assertEquals("gpt-4o", notice.logicalModel());
        assertEquals("gpt-4o-mini", notice.resolvedModel());
        assertEquals("S4_ALLOW", notice.routeReason());
        assertTrue(notice.fallback());
        assertEquals(4, notice.trace().size());
        assertTrue(notice.trace().containsKey("fallback"));
    }

    @Test
    @DisplayName("验收②：文案含恢复路径")
    void messageContainsRecovery() {
        final DowngradeNoticeService.Notice notice = service(true)
                .notice("gpt-4o", "gpt-4o-mini", "S4_NET_LOSS", false).orElseThrow();
        assertTrue(notice.message().contains("显式指定模型"), notice.message());
        assertTrue(notice.message().contains("关闭"), notice.message());
    }

    @Test
    @DisplayName("验收③：无降档不产通知；开关关闭不产通知")
    void noNotice() {
        assertFalse(DowngradeNoticeService.isDowngrade("gpt-4o", "gpt-4o", false));
        final Optional<DowngradeNoticeService.Notice> none = service(true)
                .notice("gpt-4o", "gpt-4o", "", false);
        assertTrue(none.isEmpty());
        assertTrue(service(false).notice("gpt-4o", "gpt-4o-mini", "x", true).isEmpty());
    }
}
