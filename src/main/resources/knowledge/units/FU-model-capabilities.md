# 模型能力档案（FU-model-capabilities）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-model-capabilities`（绑定路由 name：model-capabilities） | `router/index.ts:119` |
| 功能点 | 模型能力档案 | `nav.json:46` → `nav.modelCapabilities.title` |
| menuPath | **团队 → 模型能力档案** | `menu.ts:217`（team 组） |
| URL | `/model-capabilities` | `router/index.ts:118` |
| 可见角色 | ops、admin | `menu.ts:220` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `config:instances:read` | 机器可读：config:instances:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `config:instances:read` | `menu.ts:219` |
| 形态差异 | 无 | — |
| 适用版本 | ≥ v0.2.0 | `router/index.ts:117` 注释 |
| owner | 待指派 | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：模型能力档案告诉你**每个模型擅长什么**——选模型、配池时的运维参考数据（取自 `nav.modelCapabilities.subtitle`）。

v0.2.0 引入：静态画像浏览/筛选页（`router/index.ts:117` 注释）。给 ops/admin 做选型与配池决策参考，不直接面向员工。

## 怎么进

- 菜单路径：**团队 → 模型能力档案**；
- 直达 URL：`/model-capabilities`。

## 怎么用 / 怎么配

- **多维筛选**：按用途（useCase）/厂商（vendor）/服务类型（serviceType）/偏好强项（preferStrength）/最大延迟（maxLatency）组合过滤（`ModelCapabilityProfilesView.vue:15-45`）；
- **重新载入画像**：画像数据有更新后点「重新载入画像」刷新（`reloadProfiles`，`:43`）；
- **怎么用于配池**：配虚拟模型选成员时，用画像判断哪个模型适合做主（能力强/延迟低）、哪个做备（节降下限校验 `capability-floor.enabled` 也以画像能力为判定基础）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 筛不出来任何模型 | 筛选条件组合过严 | 点「重置」清空条件再逐项加回 |
| 新接入的模型不在列表里 | 画像尚未生成 | 该模型以 unknown 能力参与（不惩罚）；可用 AI 画像生成补齐（方案 T-A2） |
| 画像数据明显过期 | 画像库未刷新 | 点「重新载入画像」；仍不对请联系管理员检查画像数据源 |

（现场案例待补。）

## 锚点

- **正式名**：模型能力档案
- **别名/口语**：模型画像、能力档案、模型擅长什么、选型参考、画像库
- **症状词**：不知道选哪个模型、模型能力不清楚、画像数据过期
- **英文**：model capabilities、profile

## 起草与审核留痕

- AI 起草（2026-12-16）；画像来源链路（种子/探针/AI 生成优先级）细节待人工补口；
- 关系边：虚拟模型 依赖 本档案；`capability-floor.enabled` 影响 本档案（画像空则下限不生效）。
