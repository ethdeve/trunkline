-- security_audit.event_type 白名单扩容：补 PRICING_RULE_CHANGED、QUOTA_AMOUNT_CHANGED。
--
-- 背景：企业侧 PricingRuleController / QuotaAmountController 的变更审计经
-- ExtendedSecurityAuditService.auditSecurityEvent 落 security_audit，但 v0.1.0
-- 发布标签中的 V1 基线 CHECK 仍是 17 项，不含这两个事件 → INSERT 违反 CHECK
-- 约束，每次计价规则 / 金额额度变更审计都落库失败，只留 AUDIT_LOSS 兜底日志。
--
-- 这是 v0.1.0 发布后的增量迁移：V1 基线保持发布时内容不动，避免存量库
-- Flyway checksum 失配。AuditEventType.PERSISTABLE_TYPES（17→19 项）、本
-- CHECK 约束以及 h2/V3__audit_event_type_whitelist.sql 的 enum 值集三处
-- 必须一致，见 AuditEventType javadoc。
--
-- V1 的 CHECK 为内联匿名约束，PostgreSQL 默认命名 {table}_{column}_check；
-- 用 IF EXISTS 兜底以防命名规则差异。
alter table security_audit drop constraint if exists security_audit_event_type_check;
alter table security_audit add constraint security_audit_event_type_check
    check (event_type in ('JWT_TOKEN_ISSUED','JWT_TOKEN_REFRESHED','JWT_TOKEN_REVOKED','JWT_TOKEN_VALIDATED','JWT_TOKEN_EXPIRED','API_KEY_CREATED','API_KEY_USED','API_KEY_REVOKED','API_KEY_EXPIRED','API_KEY_UPDATED','SECURITY_ALERT','SUSPICIOUS_ACTIVITY','AUTHENTICATION_FAILED','AUTHORIZATION_FAILED','DATA_SANITIZATION','SYSTEM_CLEANUP','SYSTEM_MAINTENANCE','PRICING_RULE_CHANGED','QUOTA_AMOUNT_CHANGED'));
