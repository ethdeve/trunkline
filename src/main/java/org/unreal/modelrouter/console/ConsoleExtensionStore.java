package org.unreal.modelrouter.console;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.unreal.modelrouter.persistence.store.StoreManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * 控制台扩展功能的通用 JSON 存储底座。
 *
 * <p>背景：extract-fe-roadmap 中的净新增管理功能（提示词模板 / 适配器生命周期 /
 * API Key 审批单 / 组-角色映射）都是轻量配置数据。为了遵守「零存量：只有 V1 单一
 * 基线 + SHA256 护栏、不写升级 SQL」的红线，这些功能一律不建新表、不改 V1，
 * 统一复用 OSS 已有的通用 KV 表 {@code config_data}（{@link StoreManager}），
 * 以独立 configKey 隔离，互不影响。</p>
 *
 * <p>并发：所有读-改-写都走 {@link StoreManager#mutateConfig}，JPA 实现是事务 +
 * 悲观行锁，覆盖多副本共享同一 PG 的场景，避免整表覆盖吞掉并发写。</p>
 *
 * <p>数据形态：每个 configKey 下固定一个 {@code Map}，列表型数据放在
 * {@code items} 键下（值为 {@code List<Map<String,Object>>}）；键值型数据直接
 * 用顶层键。本类只负责存取与结构规整，不承载业务语义。</p>
 *
 * <p><b>多租户口径：全部 {@code console.*} 配置为全局共享</b>。本类承载的提示词模板、
 * Key 审批单、组-角色映射、适配器生命周期都是平台级能力，各租户看到的必须一致。
 * 落地方式不在本类做——{@code ConfigEntity#prePersist} 通过
 * {@link org.unreal.modelrouter.persistence.jpa.entity.GlobalConfigKeys} 判定，
 * 把 {@code console.} 前缀的键统一写入哨兵租户 {@code __shared__}，
 * 读取时过滤器条件 {@code tenant_id in (本租户, __shared__)} 使其对所有租户可见。
 * 因此本类无需感知租户，这是刻意的：语义归属由实体层单点决定，避免两处判断漂移。</p>
 */
@Service
public class ConsoleExtensionStore {

    /** 列表型配置中承载列表的键。 */
    public static final String ITEMS = "items";

    private final StoreManager storeManager;
    private final ObjectMapper objectMapper;

    public ConsoleExtensionStore(final StoreManager storeManager, final ObjectMapper objectMapper) {
        this.storeManager = storeManager;
        this.objectMapper = objectMapper;
    }

    /** 读取列表；配置不存在或结构异常时返回空列表（不返回 null）。 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> list(final String configKey) {
        final Map<String, Object> config = storeManager.getConfig(configKey);
        if (config == null) return new ArrayList<>();
        final Object items = config.get(ITEMS);
        if (items instanceof List<?> raw) {
            final List<Map<String, Object>> result = new ArrayList<>();
            for (final Object element : raw) {
                if (element instanceof Map<?, ?> map) {
                    result.add(castMap(map));
                }
            }
            return result;
        }
        return new ArrayList<>();
    }

    /**
     * 按 idField 幂等新增/覆盖一条记录（不存在则追加，存在则整条替换）。
     *
     * @return true 表示新增，false 表示覆盖
     */
    public boolean upsert(final String configKey, final String idField, final Map<String, Object> item) {
        final boolean[] added = {false};
        storeManager.mutateConfig(configKey, current -> {
            final Map<String, Object> config = current == null ? new LinkedHashMap<>() : current;
            final List<Map<String, Object>> items = new ArrayList<>(listFrom(config));
            final Object id = item.get(idField);
            int found = -1;
            if (id != null) {
                for (int i = 0; i < items.size(); i++) {
                    if (id.equals(items.get(i).get(idField))) { found = i; break; }
                }
            }
            if (found >= 0) items.set(found, new LinkedHashMap<>(item));
            else { items.add(new LinkedHashMap<>(item)); added[0] = true; }
            config.put(ITEMS, items);
            return config;
        });
        return added[0];
    }

    /** 按 idField 删除一条记录；不存在也幂等成功。 */
    public void delete(final String configKey, final String idField, final Object id) {
        storeManager.mutateConfig(configKey, current -> {
            if (current == null) return null;
            final List<Map<String, Object>> items = new ArrayList<>(listFrom(current));
            items.removeIf(entry -> id != null && id.equals(entry.get(idField)));
            current.put(ITEMS, items);
            return current;
        });
    }

    /**
     * 在原子读改写锁内按 idField 定位单条记录并应用 mutator（锁内条件更新）。
     *
     * <p>与「{@link #list} → 业务判断 → {@link #upsert}」的读改写序列不同，本方法把
     * 条件判断放进 {@link StoreManager#mutateConfig} 的锁内，消除 TOCTOU（典型如两个
     * 并发审批同时读到 PENDING 而双双成功）。mutator 收到记录副本，返回改写后的副本；
     * 返回 null 表示放弃本次改写（锁内不改数据）。mutator 内抛出的异常会向上传播，
     * JPA 实现下整个事务回滚。</p>
     *
     * @return 改写后的记录副本；id 不存在或 mutator 放弃时为 null
     */
    public Map<String, Object> mutateById(final String configKey, final String idField, final Object id,
                                          final UnaryOperator<Map<String, Object>> mutator) {
        final Map<String, Object>[] out = new Map[1];
        storeManager.mutateConfig(configKey, current -> {
            if (current == null) return null;
            final List<Map<String, Object>> items = listFrom(current);
            for (int i = 0; i < items.size(); i++) {
                if (id != null && id.equals(items.get(i).get(idField))) {
                    final Map<String, Object> updated = mutator.apply(new LinkedHashMap<>(items.get(i)));
                    if (updated == null) return current;
                    final List<Map<String, Object>> rewritten = new ArrayList<>(items);
                    rewritten.set(i, updated);
                    current.put(ITEMS, rewritten);
                    out[0] = new LinkedHashMap<>(updated);
                    return current;
                }
            }
            return current;
        });
        return out[0];
    }

    /**
     * 在原子读改写锁内按 matchField 查找记录；命中则原样返回，未命中则由
     * factory 生成新记录插入（锁内查建，消除「查无 → 建重」的 TOCTOU，
     * 典型如两个并发登记同名部门生成两个不同 deptId）。
     *
     * @return 命中的既有记录或新插入记录的副本
     */
    public Map<String, Object> findOrCreate(final String configKey, final String matchField, final Object matchValue,
                                            final Supplier<Map<String, Object>> factory) {
        final Map<String, Object>[] out = new Map[1];
        storeManager.mutateConfig(configKey, current -> {
            final Map<String, Object> config = current == null ? new LinkedHashMap<>() : current;
            final List<Map<String, Object>> items = new ArrayList<>(listFrom(config));
            for (final Map<String, Object> item : items) {
                if (matchValue != null && matchValue.equals(item.get(matchField))) {
                    out[0] = new LinkedHashMap<>(item);
                    return config;
                }
            }
            final Map<String, Object> created = new LinkedHashMap<>(factory.get());
            items.add(created);
            config.put(ITEMS, items);
            out[0] = new LinkedHashMap<>(created);
            return config;
        });
        return out[0];
    }

    /** 读取一个键值型配置（顶层键）。 */
    public Map<String, Object> getMap(final String configKey) {
        final Map<String, Object> config = storeManager.getConfig(configKey);
        return config == null ? new LinkedHashMap<>() : new LinkedHashMap<>(config);
    }

    /** 原子地把一组键写入键值型配置。 */
    public void putMap(final String configKey, final Map<String, Object> values) {
        storeManager.mutateConfig(configKey, current -> {
            final Map<String, Object> config = current == null ? new LinkedHashMap<>() : current;
            config.putAll(values);
            return config;
        });
    }

    /** 原子删除一个顶层键。 */
    public void removeKey(final String configKey, final String key) {
        storeManager.mutateConfig(configKey, current -> {
            if (current == null) return null;
            current.remove(key);
            return current;
        });
    }

    /** 深拷贝一份为可直接序列化的普通 Map（防止 Jackson 序列化 JPA 代理）。 */
    public Map<String, Object> plain(final Map<String, Object> source) {
        return objectMapper.convertValue(source, Map.class);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listFrom(final Map<String, Object> config) {
        final Object items = config.get(ITEMS);
        if (!(items instanceof List<?> raw)) return new ArrayList<>();
        final List<Map<String, Object>> result = new ArrayList<>();
        for (final Object element : raw) {
            if (element instanceof Map<?, ?> map) result.add(castMap(map));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(final Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
