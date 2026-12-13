-- V18：S8 省钱归因字段（《节降成本·开发落地方案》T4.10）
--
-- 给逐笔用量账本 token_usage 加五个可空归因列：
--   saving_applied   boolean  本次是否应用了节省（换模型/缓存命中等）
--   original_model   varchar  请求的逻辑模型（换模型前）
--   routed_model     varchar  实际路由到的模型
--   saved_amount     numeric  节省金额（社区版恒 null=待定价，企业版按 SavingCalculator 落）
--   price_source     varchar  取价来源/版本（与 price_version 区分：此处记归因计算所用价源）
--
-- 偏离交代：方案另列 cache_hit_tokens 独立列，但 T1.4 已定案缓存 token 走
-- metadata.cacheTokens 单一口径（账单在读），再加独立列构成双口径——本迁移不重复加该列。
-- 全部 nullable + if not exists，关闭归因时写 null，存量行不受影响。
alter table token_usage add column if not exists saving_applied boolean;
alter table token_usage add column if not exists original_model varchar(255);
alter table token_usage add column if not exists routed_model varchar(255);
alter table token_usage add column if not exists saved_amount numeric(18, 6);
alter table token_usage add column if not exists price_source varchar(64);
