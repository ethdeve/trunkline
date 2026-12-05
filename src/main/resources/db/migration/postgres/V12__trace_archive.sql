-- P9 追踪可查（上游 3.8.8 #1155 思路借鉴，本仓重写）：失败链路 7 天排障留存。
-- 与 h2/V12__trace_archive.sql 同源，方言通用。
--
-- 边界：本表只服务于「一次 5xx/异常链路在 7 天内还能按 trace_id 查回来」这一排障诉求。
--       不引入企业 archive/WORM、auditchain、哈希或签名字段，不承担合规归档或举证职责。
--       超过 retentionDays 的归档行由定时任务物理删除，不提供不可篡改承诺。
create table if not exists trace_archive (
    trace_id varchar(64) primary key,
    created_at timestamp(6) with time zone not null,
    service varchar(64),
    operation varchar(255),
    duration_ms double precision,
    status_code varchar(16),
    error_count integer not null,
    spans_json text not null
);

create index if not exists idx_trace_archive_created_at on trace_archive (created_at);
