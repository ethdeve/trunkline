-- P19 配置修改热生效（v1.5 方案 A）：版本分配计数器 + 熔断/限速版本列。
-- 与 h2/V4__p19_config_version.sql 同源，方言通用；详见该文件头部说明。
--
-- 计数器语义：last_version = 已分配的最后版本号；新版本 = 事务内原子 +1 后的值。
-- 全新安装无行按 0 → 首个快照版本 = 1；存量初始化为现存快照 max → 首个新版本 = max+1。
create table config_version_counter (
    config_key varchar(255) not null,
    last_version bigint not null,
    primary key (config_key)
);

-- 熔断/限速 JPA 独立表加版本列，写路径同事务 version += 1 后纳入跨副本轮询比较。
alter table instance_circuit_breaker add column version integer not null default 0;
alter table instance_rate_limit add column version integer not null default 0;

-- 存量初始化：快照行（version>=1）按 config_key 聚合；v0 当前行不参与。
insert into config_version_counter (config_key, last_version)
select config_key, max(version)
from config_data
where version >= 1
group by config_key;
