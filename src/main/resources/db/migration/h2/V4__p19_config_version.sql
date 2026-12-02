-- P19 配置修改热生效（v1.5 方案 A）：版本分配计数器 + 熔断/限速版本列。
--
-- 背景：原版本号分配 = max(存活快照 config_data.version) + 1。快照清理（#11）与并发写入
-- 会破坏该算法：撞号时 saveConfigVersion 幂等跳过（JpaStoreManager:160-164，静默），
-- 版本线卡死且表现为"改了不生效"。方案 A 改为计数器表 + 事务内原子递增，
-- 版本分配与快照存活彻底解耦。
--
-- 计数器语义：last_version = 当前已分配的最后版本号；分配新版本 = 事务内原子 +1 后的值。
--   * 全新安装：无计数器行，读取方按 0 处理 → 首个快照版本 = 1（v0 是当前行、不属于版本序列）
--   * 存量升级：初始化为现存快照 max(version) → 首个新版本 = max+1，不撞历史快照
--     （方案文字"max+1"指首个新版本号，计数器内存的是它的前驱 max）
--   * 快照清理后可放心删旧行：版本线从计数器读，不依赖快照存活
create table config_version_counter (
    config_key varchar(255) not null,
    last_version bigint not null,
    primary key (config_key)
);

-- 熔断/限速是 JPA 独立表，写路径直写 repository、不走 config_data，
-- 无版本线则无法纳入 ClusterConfigSyncService 的跨副本轮询比较。加列后由写路径
-- 在同事务内 version += 1（见 ServiceInstanceManager.saveCircuitBreakerConfig/saveRateLimitConfig）。
alter table instance_circuit_breaker add column version integer not null default 0;
alter table instance_rate_limit add column version integer not null default 0;

-- 存量初始化：只按 config_key 聚合（计数器表主键为 config_key，与租户无关；
-- 多租户下同一 key 各租户共享同一条递增序列，版本号不同但不会撞唯一键）。
-- 仅 version>=1 的快照行参与：v0 是当前行、不属于版本序列。
insert into config_version_counter (config_key, last_version)
select config_key, max(version)
from config_data
where version >= 1
group by config_key;
