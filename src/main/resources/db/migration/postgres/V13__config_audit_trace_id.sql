-- P9 追踪可查（上游 3.8.8 #1166 思路借鉴，本仓重写）：给配置审计补 trace_id。
-- 与 h2/V13__config_audit_trace_id.sql 同源，方言通用。
--
-- 只加 config_audit_log，由本仓新增的 ConfigAuditEventListener 写入。
-- config_change_audit_log 已有 trace_id 列（见 V1__baseline.sql），本迁移不改它；
-- security_audit 本期也不加（企业 B1 哈希链字段顺序冻结）。
--
-- 幂等：列与索引均用 if not exists，重复执行不报错。
alter table config_audit_log add column if not exists trace_id varchar(64);

create index if not exists idx_config_audit_trace_id on config_audit_log (trace_id);
