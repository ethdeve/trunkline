-- V19：模型能力画像 + 场景模板全量 DB 化（《模型能力画像与节降成本整合及动态更新方案》T3a/T3b）
--
-- 两张全局配置表：内置 JSON 降级为种子，DB 为唯一事实源。
--   model_capability_profile：19 条内置画像种子 + 运营经 REST 动态增删改
--   scenario_template：4 条内置模板种子 + REST CRUD
-- 两张表均无 tenant_id：按 canonical_id / id 全局唯一，Entity 标 @TenantShared。
-- JSON 列统一用 TEXT（H2 MODE=MySQL 兼容；不用 clob 以免双库方言差异）。
-- enabled=false 为软删除；version 为乐观锁；source=builtin/persisted。

create table if not exists model_capability_profile (
    canonical_id varchar(255) not null primary key,
    model_id varchar(255),
    vendor varchar(255),
    service_type varchar(255),
    aliases text,
    strengths text,
    use_cases text,
    function_call varchar(255),
    context_window varchar(255),
    multimodal varchar(255),
    streaming boolean,
    cost varchar(255),
    latency varchar(255),
    description text,
    source varchar(255) not null,
    reason varchar(255),
    version bigint not null default 0,
    enabled boolean not null default true,
    updated_at timestamp
);

create index if not exists idx_capability_profile_enabled on model_capability_profile(enabled);

create table if not exists scenario_template (
    id varchar(255) not null primary key,
    name varchar(255),
    description text,
    use_cases text,
    selection_json text,
    pool_json text,
    rules_json text,
    source varchar(255) not null,
    reason varchar(255),
    version bigint not null default 0,
    enabled boolean not null default true,
    updated_at timestamp
);

create index if not exists idx_scenario_template_enabled on scenario_template(enabled);
