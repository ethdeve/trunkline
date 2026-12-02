package org.unreal.modelrouter.persistence.store;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** P19 #11 快照清理策略单测（验收 7b）。 */
@DisplayName("P19 ConfigSnapshotCleaner 快照清理")
class ConfigSnapshotCleanerTest {

    private StoreManager storeManager;
    private ConfigSnapshotCleaner cleaner;

    @BeforeEach
    void setUp() {
        storeManager = mock(StoreManager.class);
        cleaner = new ConfigSnapshotCleaner(storeManager);
        ReflectionTestUtils.setField(cleaner, "keepLast", 3);
    }

    @Test
    @DisplayName("CLEAN-1: 版本未超上限时不删任何快照")
    void keepsWhenUnderLimit() {
        when(storeManager.getConfigVersions(ConfigKeys.CURRENT_CONFIG_KEY))
                .thenReturn(List.of(1, 2, 3));

        cleaner.clean();

        verify(storeManager, never()).deleteConfigVersion(anyString(), anyInt());
    }

    @Test
    @DisplayName("CLEAN-2: 超出上限时只保留最近 N-1 + 最高版本，其余删除")
    void keepsRecentAndHighest() {
        final List<Integer> versions = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
        when(storeManager.getConfigVersions(ConfigKeys.CURRENT_CONFIG_KEY)).thenReturn(versions);
        when(storeManager.getConfigVersions("security.api-keys")).thenReturn(List.of());
        when(storeManager.getConfigVersions("pool_definitions")).thenReturn(List.of());

        cleaner.clean();

        // keepLast=3 → 保留 8,9,10；删 1..7
        for (int i = 1; i <= 7; i++) {
            verify(storeManager).deleteConfigVersion(ConfigKeys.CURRENT_CONFIG_KEY, i);
        }
        verify(storeManager, never()).deleteConfigVersion(ConfigKeys.CURRENT_CONFIG_KEY, 8);
        verify(storeManager, never()).deleteConfigVersion(ConfigKeys.CURRENT_CONFIG_KEY, 9);
        verify(storeManager, never()).deleteConfigVersion(ConfigKeys.CURRENT_CONFIG_KEY, 10);
    }

    @Test
    @DisplayName("CLEAN-3: 单个 key 清理失败不影响其它 key")
    void oneKeyFailureDoesNotBlockOthers() {
        when(storeManager.getConfigVersions(ConfigKeys.CURRENT_CONFIG_KEY))
                .thenThrow(new RuntimeException("db error"));
        when(storeManager.getConfigVersions("security.api-keys"))
                .thenReturn(List.of(1, 2, 3, 4, 5));

        cleaner.clean();

        verify(storeManager, times(2)).deleteConfigVersion(eq("security.api-keys"), anyInt());
    }
}
