-- V20：运行时配置 DB 兜底层（重启丢失面全量收口）
--
-- 背景：5 处热改配置面（assistant 9 键 / 节降 A4+B21 键 / 配额 6 字段 / 响应缓存 4 字段）
-- 的运行时值此前只落内存（override map 或 properties bean），重启即丢失回落 yml。
-- 本表只存「热改过的值」（override 叠加层），不 seed 全量默认值——避免日后调代码默认值
-- 被 DB 旧行遮蔽（方案 D2）。读路径零 DB 开销：仅启动时 loadAll 一次灌入内存，
-- 运行期读内存/Redis；DB 只作持久基线（Redis 丢失/重启空窗时的救援层）。
--
-- 值分类粒度：
--   - 逐键行：config_key = trunkline.assistant.* / trunkline.savings.*，值为标量字符串；
--   - 域快照行：config_key = quota.hot / response-cache.hot，值为部分更新合并后的 JSON 快照。
--
-- 安全不变式：本表只允许存非敏感运营参数。RuntimeConfigStore.save 用白名单前缀守卫
-- （默认 trunkline.assistant. / trunkline.savings. / quota.hot / response-cache.hot），
-- 其它键一律 400 拒绝；无密钥/令牌落此表。
create table if not exists runtime_config (
    config_key   varchar(128) primary key,
    config_value varchar(4000) not null,
    updated_by   varchar(64),
    updated_at   timestamp(6)
);
