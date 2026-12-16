# 全部密钥（FU-all-keys）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-all-keys`（绑定路由 name：all-keys） | `router/index.ts:342` |
| 功能点 | 全部密钥 | `nav.json:59` → `nav.allKeys.title` |
| menuPath | **团队 → 全部密钥** | `menu.ts:236`（team 组） |
| URL | `/all-keys`（双入口之一） | `router/index.ts:341` |
| 双入口 | `/keys`（密钥管理，非菜单路由）与 `/all-keys`（菜单）**同一视图组件** `KeysView.vue` | `router/index.ts:150-154,341-345`、`KeysView.vue:8-13` |
| 可见角色 | ops、admin | `menu.ts:242` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `security:apikeys:manage` | 机器可读：security:apikeys:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `security:apikeys:manage`（两条路径由菜单权限统一派生，防漂移） | `menu.ts:238-241`、`router/index.ts:368-400`（applyMenuPermissions） |
| 形态差异 | 员工侧对应入口是「我的密钥」（只见自己的） | `menu.ts:152-159` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派 | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：全部密钥是**员工手上的所有 API Key 的管理台**——发放、限额、停用、补发（取自 `nav.allKeys.subtitle`）。

给 ops/admin 用（管理员视角）。普通员工看「我的密钥」/「我的额度」，看不到本页。

## 怎么进

- 菜单路径：**团队 → 全部密钥**；
- 直达 URL：`/all-keys`；历史链接 `/keys` 同样有效（同一视图，`KeysView.vue` 统一壳层）；
- 权限不符 → 403 页带缺失权限码 `security:apikeys:manage`。

## 怎么用 / 怎么配

- 主体为 `ApiKeyManagement` 组件（`KeysView.vue:24`）：建密钥（选可用虚拟模型）、设 token 月限额（`monthlyTokenLimit`）、启停/删除、查看归属；
- **配额口径**：密钥限额是 **token 限额**，无独立金额预算——「我的额度」页按"token 限额 × 可用模型加权均价"折算金额，两处数字自洽（`MyQuotaView.vue:16-19` 注释）；
- **发密钥的前置**：先接入厂商 → 再建虚拟模型 → 才发密钥（接入管理页引导卡第 3 步，`ProviderConsoleView.vue:609`）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 员工密钥不能用 | 密钥被停用/删除，或可用池被改 | 到本页核对该密钥状态与可用虚拟模型范围 |
| 员工说额度不够 | 密钥 `monthlyTokenLimit` 太小 | 调大该密钥 token 限额（改完员工"我的额度"进度条同步变化） |
| 密钥泄露要作废 | 安全事件 | 停用旧密钥 → 新建密钥 → 发给员工更换；审计留痕 |
| 直输 /keys 提示无权限 | 权限码不足 | 找管理员开通 ops/admin 角色 |

（现场案例待补。）

## 锚点

- **正式名**：全部密钥
- **别名/口语**：密钥管理、发密钥、发 API key、给员工发密钥、员工密钥、API Key、令牌、token 限额
- **症状词**：员工密钥不能用、密钥额度不够、密钥丢了要补、想看谁有哪些密钥、怎么给员工发 API key
- **英文**：api keys、keys

## 起草与审核留痕

- AI 起草（2026-12-16）；ApiKeyManagement 字段级操作细节待人工补口；
- 关系边：虚拟模型 前置→ 本页；我的额度 依赖 本页（限额口径）。
