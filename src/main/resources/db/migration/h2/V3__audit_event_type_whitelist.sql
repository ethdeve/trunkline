-- security_audit.event_type 白名单扩容：补 PRICING_RULE_CHANGED、QUOTA_AMOUNT_CHANGED。
--
-- 背景：企业侧 PricingRuleController / QuotaAmountController 的变更审计经
-- ExtendedSecurityAuditService.auditSecurityEvent 落 security_audit，但 v0.1.0
-- 发布标签中的 V1 基线只有 17 项，不含这两个事件 → INSERT 报 SQL 22030
-- Value not permitted for column，每次计价规则 / 金额额度变更审计都落库失败，
-- 只留 AUDIT_LOSS 兜底日志。
--
-- 这是 v0.1.0 发布后的增量迁移：V1 基线保持发布时内容不动，避免存量库
-- Flyway checksum 失配。AuditEventType.PERSISTABLE_TYPES（17→19 项）、本列
-- 的 H2 enum 值集以及 postgres/V3__audit_event_type_whitelist.sql 的 CHECK
-- 约束三处必须一致，见 AuditEventType javadoc。
--
-- 注意：H2 ENUM 按 ordinal 存值，新值只能追加到值集末尾，不得插在既有值之间，
-- 否则存量行的 ordinal 映射错位、读出的值全乱。
alter table security_audit alter column event_type set data type
    enum ('API_KEY_CREATED','API_KEY_EXPIRED','API_KEY_REVOKED','API_KEY_UPDATED','API_KEY_USED','AUTHENTICATION_FAILED','AUTHORIZATION_FAILED','DATA_SANITIZATION','JWT_TOKEN_EXPIRED','JWT_TOKEN_ISSUED','JWT_TOKEN_REFRESHED','JWT_TOKEN_REVOKED','JWT_TOKEN_VALIDATED','SECURITY_ALERT','SUSPICIOUS_ACTIVITY','SYSTEM_CLEANUP','SYSTEM_MAINTENANCE','PRICING_RULE_CHANGED','QUOTA_AMOUNT_CHANGED');
alter table security_audit alter column event_type set not null;
