# 调用观测（FU-observability）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-observability`（绑定路由 name：observability） | `router/index.ts:349` |
| 功能点 | 调用观测 | `nav.json:63` → `nav.observability.title` |
| menuPath | **团队 → 调用观测** | `menu.ts:250`（team 组） |
| URL | `/observability`（旧 `/tracing` 深链自动重定向承接，tab 名映射） | `router/index.ts:348,185-198` |
| 可见角色 | ops、admin | `menu.ts:253` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `monitoring:tokenusage:read` | 机器可读：monitoring:tokenusage:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `monitoring:tokenusage:read`；调用历史另需 `callhistory:view`；调用分析需 `tracing:dashboard:read`；追踪管理需 `tracing:config:manage` | `menu.ts:252`、`ObserveView.vue:26-28,44` |
| 形态差异 | 「全局调用分析」数据源为进程内 TraceQueryService（无 tenantId，**全租户共享一份，不按租户隔离**）；「调用历史」按 X-Tenant-Id 行级过滤 | `ObserveView.vue:15-19` 注释 |
| 适用版本 | ≥ v3.5；2026-11-05 收编「调用详情」/tracing | `ObserveView.vue:7` |
| owner | 待指派 | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：调用观测回答**"谁在什么时候调了什么、走没走通"**——调用历史是唯一事实来源，点 Trace ID 可开链路详情（取自 `nav.observability.subtitle` + 页面设计注释）。

给 ops/admin 排障与审计用。员工看自己的调用走「我的额度 → 最近几次使用」。

## 怎么进

- 菜单路径：**团队 → 调用观测**；
- 直达 URL：`/observability`；旧 `/tracing` 链接自动映射到本页（list→history、dashboard→analysis，`router/index.ts:186-197`）；
- 页面结构：**调用历史**（默认）+ **全局调用分析** 两个 tab；「高级：追踪管理」按 `tracing:config:manage` 权限折叠在页头（`ObserveView.vue:9-14,22-25`）。

## 怎么用 / 怎么配

- **调用历史**（唯一事实来源）：时间 / 员工 / 虚拟模型 / 实际路由到 / 成败 / 耗时；**点 Trace ID 打开追踪详情抽屉**（承接原"调用详情"）；支持按调用编号搜索（`ObserveView.vue:9-12,20-21`）；
- **全局调用分析**：趋势图与服务维度统计（原 /tracing 总览），需 `tracing:dashboard:read`；注意其口径是**进程内追踪存储、全租户共享**，与调用历史（api_call_history 表、按租户过滤）口径不同（`:15-19`）；
- **追踪管理**（高级）：采样率/保留策略，权限折叠面板（`:22-25`）；
- **排障配合**："谁调了什么"看本页；"现在什么坏了"看「状态监控」。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 看不到"调用分析" tab | 缺 `tracing:dashboard:read` 权限 | 找管理员开通；或先用调用历史排查 |
| trace 打不开/详情抽屉为空 | 进程内追踪存储重启即空、容量有限，超窗即查不到 | 属设计行为；用调用历史记录对照，持久化结论看状态监控 |
| 某次调用失败想看原因 | — | 调用历史定位该次 → 点 Trace ID 看链路 → 到「状态监控」看模型健康 → 熔断/限流结论回「全局配置」调参 |
| 调用记录"消失" | 高级查询 tab 已移除（2026-11-06），历史保留在调用历史 tab | 用调用历史的搜索（`ObserveView.vue:17-21`） |

（现场案例待补。）

## 锚点

- **正式名**：调用观测
- **别名/口语**：调用历史、调用详情、调用分析、链路追踪、trace、Trace ID、哪个模型出的错
- **症状词**：某次调用失败了想看原因、某次调用失败想看是哪个模型出的错、请求走到哪个模型、trace 打不开、调用记录不见了
- **英文**：observability、call history、tracing

## 起草与审核留痕

- AI 起草（2026-12-16）；追踪管理面板字段待人工补口；
- 关系边：依赖 状态监控（排障配合）；AI 智能诊断（三期 A5）将复用 traceId 直达本页。
