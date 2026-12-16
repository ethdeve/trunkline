# 用量配额（FU-quota）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-quota`（绑定路由 name：quota） | `router/index.ts:208` |
| 功能点 | 用量配额（治理台遗留入口） | `nav.json:108` → `nav.pages.usageQuota` |
| menuPath | **（非菜单路由）**——配置能力已迁至「系统 → 全局配置 → 用量配额」tab | `router/index.ts:207-211`、`StrategyView.vue:10-12` 注释 |
| URL | `/quota`（兼容入口）；主入口 `/settings/global?tab=quota` | `router/index.ts:207` |
| 可见角色 | ops、admin | `GlobalSettingsView.vue:46-52` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 权限码 | `system:accounts:manage`（全局配置页） | `menu.ts:330` |
| 形态差异 | 无 | — |
| 适用版本 | 旧台遗留兼容入口（v3.6 起收敛到全局配置） | `StrategyView.vue:10-12` |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：`/quota` 是配额配置的旧入口，**实际配置已收敛到「系统 → 全局配置 → 用量配额」tab**（`StrategyView.vue:10-12` 注释：用量配额从策略中心迁出）。

给 ops/admin：查看/配置配额账本后端与 fail-open 策略（`GlobalSettingsView.vue:46-52`）。

## 怎么进

- 兼容 URL：`/quota`（渲染 `QuotaConfigManagement` 组件，`QuotaView.vue:8-11`）；
- 推荐：菜单 **系统 → 全局配置 → 用量配额** tab。

## 怎么用 / 怎么配

- 状态卡片：配额是否启用、账本后端名（`QuotaConfigManagement.vue:8-25`）；
- 配置内容（在全局配置同款面板）：账本后端与 fail-open 策略、阈值（如 `governance.budget.threshold-percent`，`SavingsConfigKeys.java:60`）；
- 员工侧额度来自密钥 token 限额（FU-my-quota），与此处的**全局配额账本**是两层口径——别混。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 员工额度改不动 | 员工额度在「全部密钥」的 token 限额，不在此页 | 到「团队 → 全部密钥」调整 |
| 配额账本状态异常 | 后端不可用/fail-open 生效 | 看状态卡片 backend；检查持久化配置 |
| 旧链接打开样式不同 | 兼容壳层 | 改用全局配置 tab |

（现场案例待补。）

## 锚点

- **正式名**：用量配额
- **别名/口语**：配额配置、账本、fail-open、额度上限（管理员侧）
- **症状词**：配额没生效、账本连不上、员工额度从哪改
- **英文**：quota、usage quota

## 起草与审核留痕

- AI 起草（2026-12-16）；账本后端枚举待人工补口；
- 关系边：用量配额 —先后→ 全局配置（收敛）；—影响→ 我的额度（两层口径）。
