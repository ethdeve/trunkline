-- V16：G1 任务级归因标签（《节降成本·开发落地方案》T0.1）
--
-- 给两张实际记账表加四个可空标签列：task_id / business_line / feature / cost_center。
--   token_usage   —— 逐笔用量账本（showback/chargeback 口径，T0.2 以本表为准）
--   quota_ledger  —— 配额窗口聚合账本（四标签不进唯一键，仅作可选下钻维度）
-- security_audit 不改表结构：标签经 additionalData → metadata JSON 列追加（不触 B1 哈希链字段顺序）。
-- api_call_history 不打标：观测排障数据、无成交价快照、有清理调度器，不承载成本归因。
--
-- 与 h2/V16 同源；全部 nullable + if not exists，关闭打标时写入 null，存量行不受影响。
alter table token_usage add column if not exists task_id varchar(64);
alter table token_usage add column if not exists business_line varchar(64);
alter table token_usage add column if not exists feature varchar(64);
alter table token_usage add column if not exists cost_center varchar(64);

alter table quota_ledger add column if not exists task_id varchar(64);
alter table quota_ledger add column if not exists business_line varchar(64);
alter table quota_ledger add column if not exists feature varchar(64);
alter table quota_ledger add column if not exists cost_center varchar(64);
