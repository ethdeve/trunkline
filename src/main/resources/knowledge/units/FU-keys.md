# 密钥管理（FU-keys）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-keys`（绑定路由 name：keys） | `router/index.ts:151` |
| 功能点 | 密钥管理（与「全部密钥」同一视图的兼容路由） | `nav.json:105` → `nav.pages.keyManagement` |
| menuPath | **团队 → 全部密钥**（本路由不占菜单，菜单路径以 all-keys 为准） | `menu.ts:236-245`、`router/index.ts:150-154` |
| URL | `/keys`（另一入口 `/all-keys`） | `router/index.ts:150` |
| 可见角色 | ops、admin（两路由派生同一菜单权限码，防漂移） | `menu.ts:241-243`、`router/index.ts:368-400` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `security:apikeys:manage` | 机器可读：security:apikeys:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 权限码 | `security:apikeys:manage` | `menu.ts:241` |
| 形态差异 | 与「全部密钥」共用 `KeysView.vue` 壳，员工侧「我的密钥」是另一视角 | `KeysView.vue:8-13` |
| 适用版本 | 旧台兼容入口 | `menu.ts:238-240` 注释 |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：`/keys` 是「全部密钥」的另一条路由——**管理员视角的员工密钥管理台**（建/停/限额/查看），与 `/all-keys` 同一视图组件（`KeysView.vue:8-13`）。

历史原因：同一页面曾有两条路径、权限声明不一致（其中一条等于没保护）；P0-K 改造后菜单 `permission` 成唯一权威，路由权限由 `applyMenuPermissions` 自动派生，两条路径都指向 `security:apikeys:manage`（`menu.ts:238-241`、`router/index.ts:368-400`）。

## 怎么进

- 兼容 URL：`/keys`；菜单入口：**团队 → 全部密钥**（`/all-keys`）；
- 员工自己看密钥走「我的 → 我的密钥」，不走本页。

## 怎么用 / 怎么配

- 主体 `ApiKeyManagement` 组件（`KeysView.vue:24`）：建密钥（选虚拟模型）、token 月限额、启停/删除、查看归属；
- 密钥 token 限额是「我的额度」进度条的上游口径（FU-my-quota）；
- 具体字段与排障流程见 **FU-all-keys**——本单元不重复。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| `/keys` 与 `/all-keys` 权限不同？ | P0-K 后统一派生自菜单 permission | 不会不同；若遇到差异提 issue |
| 员工访问被拦 | 仅 ops/admin | 正常；用「我的密钥」 |
| 建密钥找不到模型 | 上游未接入/未建池 | 见 FU-providers / FU-model-pools |

（现场案例待补。）

## 锚点

- **正式名**：密钥管理（兼容路由）
- **别名/口语**：keys 旧地址、管理员密钥页
- **症状词**：keys 和 all-keys 是不是同一个、权限怎么不一样
- **英文**：keys（legacy route）

## 起草与审核留痕

- AI 起草（2026-12-16）；与 FU-all-keys 同源，事实不重复；
- 关系边：密钥管理 —先后→ 全部密钥（兼容→主入口）。
