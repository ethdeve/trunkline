-- V21：OSS 基础价表（基础价格功能下沉 OSS）
--
-- 把「按模型查基础单价」从企业侧下沉到 OSS：计量落库时从本表取价并固化快照，
-- 让 OSS 的账单 / 节降判定 / 助手成本在不装企业 jar 时也能算钱。
-- 表名刻意与企业侧 enterprise_model_price 隔离——两表物理隔离，
-- 企业版 billing=true 时 OSS 实现退位，本表为空表不参与取价。
--
-- 三价口径：price_input（未命中缓存输入价）/ price_output（输出价）/
-- price_cache（命中缓存输入价，缺则回落 price_input），¥/千 token、6 位小数。
-- 时间戳无 default、nullable：由 Entity 写入时手动 set（与 V20 runtime_config 同构），
-- 不用 @CreationTimestamp 依赖，避免 NOT NULL 无 DEFAULT 导致 upsert 违反约束。
create table if not exists oss_model_price (
    model_name     varchar(255) not null,
    service_type   varchar(64),
    price_input    decimal(18,6),
    price_output   decimal(18,6),
    price_cache    decimal(18,6),
    currency       varchar(8) not null default 'CNY',
    enabled        boolean not null default true,
    description    varchar(512),
    created_at     timestamp(6),
    updated_at     timestamp(6),
    primary key (model_name)
);
