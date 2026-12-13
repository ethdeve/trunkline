-- V16：G1 任务级归因标签（《节降成本·开发落地方案》T0.1）
--
-- 与 h2/V16 同源：给两张记账表加四个可空标签列。
--   token_usage  —— 逐笔用量账本（showback 口径）
--   quota_ledger —— 配额窗口聚合账本（四标签不进唯一键）
-- security_audit / api_call_history 均不改（见 h2/V16 说明）。
--
-- 全部 nullable + if not exists，重复执行不报错、存量行不受影响。
alter table token_usage add column if not exists task_id varchar(64);
alter table token_usage add column if not exists business_line varchar(64);
alter table token_usage add column if not exists feature varchar(64);
alter table token_usage add column if not exists cost_center varchar(64);

alter table quota_ledger add column if not exists task_id varchar(64);
alter table quota_ledger add column if not exists business_line varchar(64);
alter table quota_ledger add column if not exists feature varchar(64);
alter table quota_ledger add column if not exists cost_center varchar(64);
