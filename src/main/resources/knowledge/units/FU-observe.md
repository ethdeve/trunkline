# 观测中心（FU-observe）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-observe`（绑定路由 name：observe） | `router/index.ts:174` |
| 功能点 | 观测中心（旧台遗留入口） | `nav.json:105` → `nav.pages.observeCenter` |
| menuPath | **（非菜单路由）**——已并入「团队 → 调用观测」 | `router/index.ts:171-177`、`menu.ts:250` |
| URL | `/observe`（保留兼容）；主入口 `/observability` | `router/index.ts:173` |
| 可见角色 | ops、admin | `menu.ts:250-256`（新入口同一权限） |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `monitoring:tokenusage:read` | 机器可读：monitoring:tokenusage:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 权限码 | `monitoring:tokenusage:read` | `menu.ts:252` |
| 形态差异 | 无 | — |
| 适用版本 | 旧台遗留兼容入口 | `router/index.ts:171` 注释 |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：`/observe` 是旧台遗留的观测中心入口，**实际内容就是「调用观测」**——历史链接/书签仍可用，日常请走 `/observability`（`router/index.ts:171-177`）。

给 ops/admin；新用户直接用「团队 → 调用观测」。

## 怎么进

- 兼容 URL：`/observe`；推荐：菜单 **团队 → 调用观测**（`/observability`）；
- 调用详情旧入口 `/tracing` 也已并入（重定向到 `/observability`，`router/index.ts:179-197`）。

## 怎么用 / 怎么配

- 页面与 `FU-observability` 同一视图组件（`ObserveView.vue`）：调用历史（默认）+ 全局调用分析 + 追踪管理折叠面板；
- 能力说明、权限细分（callhistory:view / tracing:dashboard:read / tracing:config:manage）、排障流程见 **FU-observability**——本单元不重复。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 从旧书签打开 `/observe` 没看到新 tab | 这是兼容路由 | 改用 `/observability` 或菜单入口 |
| 权限报错 | 同调用观测 | 见 FU-observability 排障表 |

（现场案例待补。）

## 锚点

- **正式名**：观测中心（旧入口）
- **别名/口语**：老观测页、observe 旧地址
- **症状词**：旧书签打不开、observe 和 observability 不一样
- **英文**：observe center（legacy）

## 起草与审核留痕

- AI 起草（2026-12-16）；兼容入口单元，事实引用指向 `FU-observability`；
- 关系边：观测中心 —先后→ 调用观测（旧→新）。
