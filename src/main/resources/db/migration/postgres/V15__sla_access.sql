-- V15：SLA 接入凭据（P17，上游 3.9.1 issue #1174 移植）
--
-- 与 h2/V15 同源：三张机器身份凭据表，无 unique 约束与二级索引。
-- 摘要唯一性由服务层保证，一次性语义由条件 UPDATE（used_at is null）保证。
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
