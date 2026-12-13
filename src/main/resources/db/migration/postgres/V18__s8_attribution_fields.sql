-- V18：S8 省钱归因字段（与 h2/V18 同源）
--
-- 偏离交代：cache_hit_tokens 已在 V4.2 定案走 metadata.cacheTokens 单一口径，
-- 本迁移不重复加该列，避免双口径。五列全部 nullable，存量行不受影响。
alter table token_usage add column if not exists saving_applied boolean;
alter table token_usage add column if not exists original_model varchar(255);
alter table token_usage add column if not exists routed_model varchar(255);
alter table token_usage add column if not exists saved_amount numeric(18, 6);
alter table token_usage add column if not exists price_source varchar(64);
