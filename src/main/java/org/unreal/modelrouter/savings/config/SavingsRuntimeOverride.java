package org.unreal.modelrouter.savings.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 节降成本运行时覆盖值载体（C0.1）。
 *
 * <p>只存 A/B 类键的运行时值：写入本机立即生效，<b>重启后回落到 DB 兜底基线
 * （{@code runtime_config}），无基线再回落到 yml</b>。启动加载由
 * {@code SavingsConfigService#loadFromDb()} 完成。多副本部署下 A 类的事实源是 Redis，
 * 本类仅作为单副本/纯 OSS 部署的 A 类载体与全部署形态的 B 类载体。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public final class SavingsRuntimeOverride {

    private final Map<String, Object> overrides = new ConcurrentHashMap<>();

    /** 读取覆盖值；无覆盖返回 null。 */
    public Object get(final String fullKey) {
        return overrides.get(fullKey);
    }

    /** 写入覆盖值。 */
    public void put(final String fullKey, final Object value) {
        overrides.put(fullKey, value);
    }

    /** 移除单个覆盖值（回落 yml）。 */
    public void remove(final String fullKey) {
        overrides.remove(fullKey);
    }

    /** 清空全部覆盖值——回滚点：全部回落 yml。 */
    public void clear() {
        overrides.clear();
        log.info("节降成本运行时覆盖已清空，全部回落 yml 静态值");
    }
}
