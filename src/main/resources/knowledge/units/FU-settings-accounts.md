# 账号管理（FU-settings-accounts）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-settings-accounts`（绑定路由 name：settings-accounts） | `router/index.ts:243` |
| 功能点 | 账号管理 | `nav.json:72` → `nav.accounts.title` |
| menuPath | **系统 → 账号管理** | `menu.ts:273`（system 组） |
| URL | `/settings/accounts` | `router/index.ts:241` |
| 可见角色 | admin（ops 不可见；本分组只有一个子页签不出页签栏） | `menu.ts:276`、`SettingsView.vue:13-14` |
| 可见角色码 | `admin` | 机器可读：admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user-ops` | 机器可读：deny-user-ops（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不是管理员（user 或 ops）时，不得给出本功能点的菜单路径、配置项与操作步骤；回答：「这是管理员专属配置，仅管理员可查看和修改，请联系系统管理员处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `system:accounts:manage` | `menu.ts:275` |
| 形态差异 | 「组织」子页（groupRoles，企业身份治理/SCIM）为企业专属，OSS 灰态锁不展示 | `menu.ts:372-381`（ENTERPRISE_ONLY_SUBS）、`SettingsView.vue:78` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派 | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：账号管理管**员工的账号和权限**——建账号、配角色、停用离职人员（取自 `nav.accounts.subtitle`）。

仅 admin 可见可用；是本系统身份与授权的人工入口。

## 怎么进

- 菜单路径：**系统 → 账号管理**；
- 直达 URL：`/settings/accounts`；
- 该分组只有一个可选子页签（`accounts` → `JwtAccountManagement`），页面直接呈现内容、不出子页签栏（`SettingsView.vue:13-14,78,116`）；
- 企业「组织」子页 `groupRoles` 在 OSS 由 `isSubLocked` 过滤，深链 `?sub=groupRoles` 回退首个可进入子页（`SettingsView.vue:206,214-217`）。

## 怎么用 / 怎么配

- 主体为 `JwtAccountManagement` 组件（`SettingsView.vue:116`）：新建/编辑账号、角色与部门字段、启停；
- **三角色模型**：user（员工）/ ops（运维）/ admin（管理员），与 JWT 的 USER/OPERATOR/ADMIN 重映射（`menu.ts:7-9`、`stores/user.ts`）；
- **固定角色授权**：社区版权权固定化（无可配置 RBAC），菜单 `permission` 只是"码 → 最低逻辑角色"映射键，后端由固定角色矩阵按角色裁决（`menu.ts:9-10`）；
- **部门字段**：团队用量按部门维度拆账时，部门候选取账号/组织字段——企业组织同步另由 SCIM 提供（`menu.ts:363-365` 注释）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 看不到「账号管理」菜单 | 当前不是 admin 角色 | 用 admin 账号登录；角色不足的直输 URL 走 403 |
| 新员工开不了账号 | 权限码 `system:accounts:manage` 不足 | 找平台超管/现有 admin 开通 |
| 员工角色不对导致菜单缺项 | 逻辑角色映射与 JWT 角色不一致 | 在本页核对账号角色（USER/OPERATOR/ADMIN ↔ user/ops/admin） |
| 企业「组织」子页进不去 | OSS 社区版无企业身份治理（灰态锁） | 正常形态差异，需企业版 license |
| 离职人员需停用 | — | 本页停用账号；密钥侧另到「全部密钥」停用其 API Key 双线收口 |

（现场案例待补。）

## 锚点

- **正式名**：账号管理
- **别名/口语**：员工账号、加人、开账号、权限设置、角色、重置密码、禁用账号
- **症状词**：新员工要开账号、有人离职要停用、想给某人提权、密码忘了
- **英文**：accounts、users、roles

## 起草与审核留痕

- AI 起草（2026-12-16）；账号字段级细节（密码重置流程）待人工补口；
- 关系边：账号管理 影响 团队用量（部门维度来源）；账号管理 前置 密钥发放。
