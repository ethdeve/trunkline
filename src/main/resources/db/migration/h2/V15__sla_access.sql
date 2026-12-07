-- V15：SLA 接入凭据（P17，上游 3.9.1 issue #1174 移植）
--
-- 三张表支撑「一次性接入令牌 → 长期刷新凭据」：
--   sla_service_accounts  外部机器主体（社区版只支持 SLA_READONLY 模板）
--   sla_bootstrap_tokens  一次性接入令牌（只存 SHA-256 摘要、可绑来源 IP、一次性）
--   sla_refresh_tokens    长期刷新凭据（只存摘要、可吊销、滚动续期 + 365 天绝对上限）
--
-- 不建 unique 约束/二级索引：摘要唯一性由服务层 findByTokenHash 保证，
-- 随机令牌碰撞概率可忽略；条件 UPDATE（used_at is null）兜并发双花。
create table if not exists sla_service_accounts (
    account_id varchar(64) primary key,
    name varchar(64) not null,
    role_template varchar(32) not null,
    enabled boolean not null,
    created_by varchar(64),
    created_at timestamp(6) not null,
    last_seen_at timestamp(6)
);

create table if not exists sla_bootstrap_tokens (
    token_id varchar(64) primary key,
    account_id varchar(64) not null,
    token_hash varchar(128) not null,
    expires_at timestamp(6) not null,
    used_at timestamp(6),
    revoked_at timestamp(6),
    allowed_ip varchar(64),
    created_by varchar(64),
    created_at timestamp(6) not null
);

create table if not exists sla_refresh_tokens (
    token_id varchar(64) primary key,
    account_id varchar(64) not null,
    token_hash varchar(128) not null,
    issued_at timestamp(6) not null,
    expires_at timestamp(6) not null,
    absolute_expires_at timestamp(6),
    revoked_at timestamp(6),
    last_used_at timestamp(6),
    client_ip varchar(64)
);
