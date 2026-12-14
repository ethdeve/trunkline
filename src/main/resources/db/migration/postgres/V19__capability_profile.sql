-- V19：模型能力画像 + 场景模板全量 DB 化（《模型能力画像与节降成本整合及动态更新方案》T3a/T3b）
--
-- 与 h2/V19__capability_profile.sql 同源；差异仅物理类型：H2 用 text/timestamp，
-- PostgreSQL 用 TEXT/TIMESTAMP。两张全局配置表无 tenant_id（@TenantShared），
-- JSON 列统一 TEXT，enabled=false 软删，version 乐观锁。

create table if not exists model_capability_profile (
    canonical_id varchar(255) not null primary key,
    model_id varchar(255),
    vendor varchar(255),
    service_type varchar(255),
    aliases TEXT,
    strengths TEXT,
    use_cases TEXT,
    function_call varchar(255),
    context_window varchar(255),
    multimodal varchar(255),
    streaming boolean,
    cost varchar(255),
    latency varchar(255),
    description TEXT,
    source varchar(255) not null,
    reason varchar(255),
    version bigint not null default 0,
    enabled boolean not null default true,
    updated_at TIMESTAMP
);

create index if not exists idx_capability_profile_enabled on model_capability_profile(enabled);

create table if not exists scenario_template (
    id varchar(255) not null primary key,
    name varchar(255),
    description TEXT,
    use_cases TEXT,
    selection_json TEXT,
    pool_json TEXT,
    rules_json TEXT,
    source varchar(255) not null,
    reason varchar(255),
    version bigint not null default 0,
    enabled boolean not null default true,
    updated_at TIMESTAMP
);

create index if not exists idx_scenario_template_enabled on scenario_template(enabled);
