# 审计合规（FU-settings-audit-versions）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-settings-audit-versions`（绑定路由 name：settings-audit-versions） | `router/index.ts:254` |
| 功能点 | 审计合规 | `nav.json:79` → `nav.auditVersions.title` |
| menuPath | **系统 → 审计合规** | `menu.ts:318`（system 组） |
| URL | `/settings/audit-versions` | `router/index.ts:253` |
| 可见角色 | admin | `menu.ts:321` |
| 可见角色码 | `admin` | 机器可读：admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user-ops` | 机器可读：deny-user-ops（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不是管理员（user 或 ops）时，不得给出本功能点的菜单路径、配置项与操作步骤；回答：「这是管理员专属配置，仅管理员可查看和修改，请联系系统管理员处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `system:accounts:manage` | `menu.ts:320` |
| 形态差异 | 「合规证据」（B1 哈希链）「合规归档」（B7 WORM）「安全报告」为企业子页 | `menu.ts:361-362`、`SettingsView.vue:124-126` |
| 适用版本 | ≥ v3.5（保留项，维持旧皮肤与位置） | `menu.ts:317` 注释 |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：审计日志 / 配置版本——**查谁在什么时候做了什么、配置改了哪些版本**（取自 `nav.auditVersions.subtitle`）。

给 admin：这是保留项（用户决策 #4，维持现状皮肤与位置，`menu.ts:317`）。五个子页签（`SettingsView.vue:80`）：`audit`（OSS）/ `versions`（OSS）/ `evidence`（企业）/ `archive`（企业）/ `securityReport`（企业）。

## 怎么进

- 菜单路径：**系统 → 审计合规**；直达 URL：`/settings/audit-versions`；
- 配置版本变更历史也可从「模型分类」页按钮跳入（`ServiceManagement.vue:5` 指向 `/settings?tab=auditVersions&sub=versions`，自动映射）。

## 怎么用 / 怎么配

- **审计日志**（`AuditLogManagement.vue`）：刷新、导出 CSV/Excel/JSON（`:4-19`）、统计概览；
- **配置版本**（`VersionManagement.vue:1-20`）：版本列表、状态标签（current/历史）、应用/删除/查看说明（help 区 `:13-17`）；
- 企业子页（evidence/archive/securityReport）：走 EnterpriseModuleHost 从企业 jar 加载（`SettingsView.vue:124-126`），OSS 灰态锁。

**AI 相关留痕口径**：AI 问答/巡检/诊断的审计事件写进同一审计体系（action=`ASSISTANT_*`，复用 `SYSTEM_MAINTENANCE` 类型），可在本页查询；出域细节（送了哪些键/条目）以摘要形式记在 metadata，不记 prompt 原文。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 合规证据/归档子页锁着 | 企业 B1/B7 能力，OSS 无 | 正常形态差异，需企业版 license |
| 审计日志导不出 | 权限或后端错误 | 确认 admin 权限；检查导出端点日志 |
| 找不到 AI 问答记录 | 按 action 过滤（ASSISTANT_QA 等） | 在审计日志按 action 筛选；A6 影响解释并入 ASSISTANT_QA |
| 配置版本看不到新版本 | 点刷新（版本列表有独立刷新按钮） | `VersionManagement.vue:4-10` |

（现场案例待补。）

## 锚点

- **正式名**：审计合规
- **别名/口语**：审计日志、配置版本、查操作记录、谁改的配置、合规证据
- **症状词**：审计记录找不到、版本回退、导出失败、证据页灰的
- **英文**：audit、versions、compliance

## 起草与审核留痕

- AI 起草（2026-12-16）；审计字段/版本操作细节待人工补口；
- 关系边：审计合规 —依赖→ 全局配置（配置变更产生版本）；AI 审计 action 口径见方案 §6.2。
