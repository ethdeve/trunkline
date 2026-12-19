# 平台总览（FU-overview）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-overview`（绑定路由 name：overview） | `router/index.ts:77` |
| 功能点 | 平台总览 | `nav.json:10` → `nav.platformOverview.title` |
| menuPath | **平台 → 平台总览** | `menu.ts:129`（独立置顶分组） |
| URL | `/overview` | `router/index.ts:76` |
| 可见角色 | **仅平台超管**（`roles: [ops, admin]` + `requireGlobalAdmin: true` 双层；租户级 admin/ops 第一屏落 /team） | `menu.ts:131-133`、`landing.ts:18-27` |
| 可见角色码 | `admin+globalAdmin` | 机器可读：admin+globalAdmin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `monitoring:tokenusage:read` | 机器可读：monitoring:tokenusage:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-non-global-admin` | 机器可读：deny-non-global-admin（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不是平台超管时（含租户级 admin/ops/user），不得给出本功能点的菜单路径与操作步骤；回答：「这是平台超管专属功能，租户级管理员也看不到，请联系平台运维方处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `monitoring:tokenusage:read` | `menu.ts:131` |
| 形态差异 | 企业租户用量排行端点不可用时（非企业版/未开 billing/失败）该卡片为空；用量模块支持 **token/费用口径切换**：`basicPricing`（OSS 基础价）或 `billing` 解锁且本月窗口有已定价用量才可切费用，否则自动回退 token | `OverviewView.vue:35-36,41` |
| 适用版本 | ≥ v3.5（阶段 R 可见性收紧后） | `menu.ts:123-127` 注释 |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-19 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：平台超管的全局第一屏——**平台正常吗、全平台用了多少、有什么不对劲**（取自 `nav.platformOverview.subtitle`）。

给**平台超管**专属：数据源为跨租户全局 statistics（`menu.ts:123-127` 注释），租户级 ADMIN 与 ops 看到即越权泄漏面——被菜单过滤和路由守卫双层挡住，第一屏落 `/team`。文案禁写「跨租户/全平台」的误导口径要按 `router/index.ts:73-74` 的约束理解（COMPANY = 当前租户内全公司；本页是唯一例外：全局统计页，超管专属）。

## 怎么进

- 菜单路径：**平台 → 平台总览**（整组仅一项，非超管整组隐藏）；直达 URL：`/overview`；
- 平台超管登录后第一屏落本页（`landing.ts:21`）；租户级 admin/ops 落 `/team`、员工落 `/my-quota`。

## 怎么用 / 怎么配

- 页面结构（`OverviewView.vue:7-17` 组件）：头部卡片（HeaderCards）、服务状态条（ServiceStatusBar）、待办面板（TodoPanel）、用量图表（UsageCharts）、配额预测（QuotaForecastCard）、排行（RankingPanel）；
- 平台健康检查：`usePlatformHealthCheck(head, status)` 组合式（`OverviewView.vue:32`）；
- 用户 Top5：按 token 降序（API Key 调用的 userId 即密钥持有人，天然含密钥用量，`:40`）；
- **token/费用口径切换**：近 30 天趋势、用户 Top5、部门排行、模型 Top5、用途分布、配额触顶预测 6 个模块共用一个口径开关；费用口径按金额降序展示，金额 = 已定价用量按落库价格快照聚合（OSS 基础价表 `oss_model_price`，V21 下沉）。`basicPricing`/`billing` 未解锁或本月窗口无已定价用量时开关隐藏/自动回退 token（未定价 ≠ ¥0）；
- 企业租户排行：端点不可用时为空（非企业版/未开 billing/失败，`:27-28`）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 看不到"平台"菜单组 | 非平台超管（租户级 admin 扁平角色也不够） | 正常；第一屏落团队用量（`landing.ts:25`） |
| 租户排行卡片空 | 非企业版/未开 billing/端点失败 | 正常降级（`:27-28`） |
| 费用口径切不过去/自动回退 token | `basicPricing`（OSS 基础价）/`billing` 未解锁，或本月窗口内没有已定价用量（模型未配价，未定价 ≠ ¥0） | 管理员在「接入管理 → 模型配置」价格列配价；配价后新用量即可按费用统计 |
| 直输 `/overview` 被拦 | 全局作用域校验 | `router/index.ts:480-485` 跳 403（role=PLATFORM_ADMIN） |
| 数字和团队用量对不上 | 本页是全局统计（超管专属），团队用量是租户内 | 口径不同，属预期 |

（现场案例待补。）

## 锚点

- **正式名**：平台总览
- **别名/口语**：第一屏、全局总览、平台健康、平台用了多少
- **症状词**：看不到平台菜单、租户排行是空的、超管第一屏在哪
- **英文**：platform overview

## 起草与审核留痕

- AI 起草（2026-12-16）；卡片字段细节待人工补口；
- 关系边：平台总览 —依赖→ 平台超管作用域；—先后→ 团队用量（角色分叉见 SC-first-steps）。
