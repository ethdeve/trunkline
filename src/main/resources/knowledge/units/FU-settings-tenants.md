# 租户管理（FU-settings-tenants）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-settings-tenants`（绑定路由 name：settings-tenants） | `router/index.ts:266` |
| 功能点 | 租户管理 | `nav.json:87` → `nav.tenants.title` |
| menuPath | **系统 → 租户管理** | `menu.ts:293`（system 组） |
| URL | `/settings/tenants` | `router/index.ts:265` |
| 可见角色 | **仅平台超管**（`requireGlobalAdmin: true`；roles: admin + 全局作用域双层判定） | `menu.ts:297-299`、`router/index.ts:478-485` |
| 可见角色码 | `admin+globalAdmin` | 机器可读：admin+globalAdmin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-non-global-admin` | 机器可读：deny-non-global-admin（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不是平台超管时（含租户级 admin/ops/user），不得给出本功能点的菜单路径与操作步骤；回答：「这是平台超管专属功能，租户级管理员也看不到，请联系平台运维方处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `system:accounts:manage` | `menu.ts:295` |
| 形态差异 | **企业专属**：社区版灰态锁（enterpriseOnly + feature: tenant-management），手输 URL 被路由守卫拦回 | `menu.ts:300-301`、`router/index.ts:448-459` |
| 适用版本 | 企业版 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：开通租户、停用租户并验证数据隔离（取自 `nav.tenants.subtitle`）。

给**平台超管**——租户级 ADMIN 即便扁平角色是 admin 也被全局作用域判定挡住（`menu.ts:297-299` 注释）。企业版专属模块，社区版菜单显示灰态锁（可见但不可进入）。

## 怎么进

- 菜单路径：**系统 → 租户管理**（企业版、平台超管可见）；直达 URL：`/settings/tenants`；
- 社区版/非超管：点击弹"升级企业版"提示，手输 URL 由 `ENTERPRISE_ONLY_PATHS` 守卫重定向回 `/my-quota`（`router/index.ts:448-459`、`menu.ts:352-356`）。

## 怎么用 / 怎么配

- 页面由 `EnterpriseModuleHost` 加载企业 jar 的 tenants 页（`SettingsView.vue:127`）；本仓仅有承载壳，具体字段以企业版页面为准；
- 企业版内仍按 `tenant-management` 功能位门控——未解锁显示灰态锁（`menu.ts:291-292` 注释）；
- **L3 禁区**：租户隔离开关属 AI 禁区——AI 只能解释此菜单路径与前置条件，永远不生成写请求。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 社区版菜单灰着/点不动 | 企业专属模块，OSS 无对应端点 | 正常；需企业版 license |
| 租户级 admin 看不到菜单 | `requireGlobalAdmin` 要求平台超管作用域 | 找平台超管操作 |
| 企业版内仍锁着 | `tenant-management` 功能位未解锁 | 检查 license 功能位 |
| AI 能帮我开租户/切隔离吗 | L3 禁区 | AI 只解释路径，不代操作；由平台超管人工执行 |

（现场案例待补。）

## 锚点

- **正式名**：租户管理
- **别名/口语**：开租户、停用租户、租户隔离、多租户、tenant
- **症状词**：租户菜单灰的、租户隔离怎么验证、看不到租户管理
- **英文**：tenants、tenant management

## 起草与审核留痕

- AI 起草（2026-12-16）；企业页具体字段不在 OSS 仓，如实标注"以企业版页面为准"；
- 关系边：租户管理 —前置依赖→ 企业版 license（feature 位）；—影响→ 企业管理。
