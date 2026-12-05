-- V7：登录保护配置（P14，上游 3.9.1 issue #1176 对应）
--
-- 背景：登录端点此前既不限速也不累计失败次数，可无限撞库且无告警。本迁移：
--   1. 建单行配置表 security_login_guard_config（YAML 提供首次初始值、之后以库为准，
--      与 jwt_accounts 同口径，见 LoginGuardConfigService#seedIfEmpty）；
--   2. 把 security_audit.event_type 库级枚举扩到 22 项，新增
--      BRUTE_FORCE_ATTEMPT / LOGIN_GUARD_CONFIG_CHANGED / LOGIN_GUARD_UNLOCKED。
--      手法与 V3 相同；不补这一段，写这三类审计会报 SQL 22030 Value not permitted，
--      而持久化出口 AUDIT_LOSS 抛错 ⇒ 审计轨迹缺项。
--
-- H2 ENUM 按 ordinal 存值，新值只能追加到 V3 那 19 项的末尾，不得插在既有值之间，
-- 否则存量行的 ordinal 映射错位、读出的值全乱。
create table if not exists security_login_guard_config (
    config_id varchar(32) primary key,
    max_failures_per_principal integer not null,
    max_failures_per_ip integer not null,
    window_minutes integer not null,
    lock_minutes integer not null,
    updated_by varchar(64),
    updated_at timestamp(6)
);

alter table security_audit alter column event_type set data type
    enum ('API_KEY_CREATED','API_KEY_EXPIRED','API_KEY_REVOKED','API_KEY_UPDATED','API_KEY_USED','AUTHENTICATION_FAILED','AUTHORIZATION_FAILED','DATA_SANITIZATION','JWT_TOKEN_EXPIRED','JWT_TOKEN_ISSUED','JWT_TOKEN_REFRESHED','JWT_TOKEN_REVOKED','JWT_TOKEN_VALIDATED','SECURITY_ALERT','SUSPICIOUS_ACTIVITY','SYSTEM_CLEANUP','SYSTEM_MAINTENANCE','PRICING_RULE_CHANGED','QUOTA_AMOUNT_CHANGED','BRUTE_FORCE_ATTEMPT','LOGIN_GUARD_CONFIG_CHANGED','LOGIN_GUARD_UNLOCKED');
alter table security_audit alter column event_type set not null;
