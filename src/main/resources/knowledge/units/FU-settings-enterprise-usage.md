# 企业用量总览（FU-settings-enterprise-usage）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-settings-enterprise-usage`（绑定路由 name：settings-enterprise-usage） | `router/index.ts:283` |
| 功能点 | 企业用量总览 | `nav.json:95` → `nav.usageOverview.title` |
| menuPath | **企业管理 → 用量 tab**（深链 `/settings/enterprise/usage`，非独立菜单项） | `router/index.ts:277-280`、`menu.ts:108-109` 注释 |
| URL | `/settings/enterprise/usage` | `router/index.ts:281` |
| 可见角色 | AUDITOR 可凭 `enterprise:usage:read` 放行（非菜单路由按 meta.permissions 判定） | `router/index.ts:278-288` |
| 可见角色码 | `auditor` | 机器可读：auditor（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `enterprise:usage:read` | 机器可读：enterprise:usage:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-non-auditor` | 机器可读：deny-non-auditor（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不属于审计角色时，不得给出本视图的入口与数据口径；回答：「这是审计员专属视图，仅审计角色可见，如需审计数据请联系审计负责人」。 OSS 形态下即使角色匹配也不给企业侧路径与步骤，须诚实说明该功能为企业版专属、当前形态不可用。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `enterprise:usage:read` | `router/index.ts:287` |
| 形态差异 | **企业专属 + N≥2 租户门槛**：community 灰态锁；活跃租户数<2 时菜单隐藏/手输 URL 回我的额度 | `menu.ts:302`、`router/index.ts:486-495` |
| 适用版本 | 企业版 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：按租户汇总本月用量与成本，**只读、不提供明细下钻**（取自 `nav.usageOverview.subtitle`）。

给企业版管理员/AUDITOR：全局作用域汇总页，不随当前租户切换（显示全局徽章，`router/index.ts:284-285`）。

## 怎么进

- 深链 URL：`/settings/enterprise/usage`（独立承载壳，不带企业管理 tab 栏，`SettingsView.vue:110-113`）；或 **系统 → 企业管理 → 用量** tab；
- 企业版且 N≥2 活跃租户才可见；社区版灰态锁，手输 URL 被守卫拦回（`router/index.ts:448-459,486-495`）。

## 怎么用 / 怎么配

- 数据源为企业视图（`EnterpriseModuleHost` 加载，`SettingsView.vue:114,133`），本仓仅承载壳；
- 只读汇总：按租户列出本月 token 用量与成本；**无明细下钻**——这是刻意口径（`nav.usageOverview.subtitle`）；
- 用量 tab 在企业管理聚合页内也可用（`SettingsView.vue:83` 的 `usage`）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 菜单看不到用量总览 | 活跃租户数 <2（`minTenants`）或社区版 | 正常门槛；N≥2 后显示 |
| 只有汇总不能点明细 | 产品口径：只读、不下钻 | 需要明细去「团队用量」按租户维度查（若权限允许） |
| AUDITOR 能进吗 | 能——非菜单路由按 `enterprise:usage:read` 判定 | `router/index.ts:278-288` |
| 显示的是哪个租户的数据 | 全局汇总，不随当前租户切换 | 设计如此（全局徽章标识） |

（现场案例待补。）

## 锚点

- **正式名**：企业用量总览
- **别名/口语**：按租户看用量、租户成本汇总、usage overview
- **症状词**：用量总览看不到、租户数不够、不能下钻明细
- **英文**：enterprise usage overview

## 起草与审核留痕

- AI 起草（2026-12-16）；企业视图字段不在 OSS 仓，如实标注；
- 关系边：企业用量总览 —依赖→ 企业管理（承载）/ 企业版 license / N≥2 租户。
