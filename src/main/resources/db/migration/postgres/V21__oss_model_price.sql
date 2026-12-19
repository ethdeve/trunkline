-- V21：OSS 基础价表（与 h2/V21 同批）
--
-- 建 oss_model_price：模型名主键 + 输入/输出/缓存三价（¥/千 token，6 位小数），
-- 时间戳 nullable 由 Entity 手动 set（与 V20 runtime_config 同构，幂等 create if not exists）。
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
