-- V7：登录保护配置（P14，上游 3.9.1 issue #1176 对应）
--
-- 与 h2/V7 同批：建单行配置表 security_login_guard_config + 扩审计白名单到 22 项。
-- PostgreSQL CHECK 约束重建，手法与 V3 相同（V1 的 CHECK 为内联匿名约束，
-- PG 默认命名 {table}_{column}_check，用 IF EXISTS 兜底命名差异）。
alter table security_audit drop constraint if exists security_audit_event_type_check;
alter table security_audit add constraint security_audit_event_type_check
    check (event_type in ('JWT_TOKEN_ISSUED','JWT_TOKEN_REFRESHED','JWT_TOKEN_REVOKED','JWT_TOKEN_VALIDATED','JWT_TOKEN_EXPIRED','API_KEY_CREATED','API_KEY_USED','API_KEY_REVOKED','API_KEY_EXPIRED','API_KEY_UPDATED','SECURITY_ALERT','SUSPICIOUS_ACTIVITY','AUTHENTICATION_FAILED','AUTHORIZATION_FAILED','DATA_SANITIZATION','SYSTEM_CLEANUP','SYSTEM_MAINTENANCE','PRICING_RULE_CHANGED','QUOTA_AMOUNT_CHANGED','BRUTE_FORCE_ATTEMPT','LOGIN_GUARD_CONFIG_CHANGED','LOGIN_GUARD_UNLOCKED'));

create table if not exists security_login_guard_config (
    config_id varchar(32) primary key,
    max_failures_per_principal integer not null,
    max_failures_per_ip integer not null,
    window_minutes integer not null,
    lock_minutes integer not null,
    updated_by varchar(64),
    updated_at timestamp(6)
);
