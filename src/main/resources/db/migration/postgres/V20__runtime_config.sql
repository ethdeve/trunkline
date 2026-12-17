-- V20：运行时配置 DB 兜底层（与 h2/V20 同批）
--
-- 建 runtime_config 键值兜底表：逐键行（assistant/节降热改键）+ 域快照行（quota/response-cache）。
-- 只存热改值，不 seed 默认值；白名单前缀由 RuntimeConfigStore 守卫，拒绝敏感键落库。
-- 手法与 V7 相同（create table if not exists），幂等。
create table if not exists runtime_config (
    config_key   varchar(128) primary key,
    config_value varchar(4000) not null,
    updated_by   varchar(64),
    updated_at   timestamp(6)
);
