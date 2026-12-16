# 模型配置（FU-settings-model-config）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-settings-model-config`（绑定路由 name：settings-model-config） | `router/index.ts:248` |
| 功能点 | 模型配置 | `nav.json:75` → `nav.modelConfig.title` |
| menuPath | **系统 → 模型配置** | `menu.ts:281`（system 组） |
| URL | `/settings/model-config` | `router/index.ts:247` |
| 可见角色 | admin；ops 置灰可见（点击进 403 页） | `menu.ts:284-286` |
| 可见角色码 | `admin` | 机器可读：admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user-ops` | 机器可读：deny-user-ops（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不是管理员（user 或 ops）时，不得给出本功能点的菜单路径、配置项与操作步骤；回答：「这是管理员专属配置，仅管理员可查看和修改，请联系系统管理员处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `system:accounts:manage` | `menu.ts:283` |
| 形态差异 | 「提示词模板」「适配器生命周期」子页为企业专属（OSS 隐藏/灰态锁） | `menu.ts:365-366`、`SettingsView.vue:121-122` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：厂商预设 / 模型分类 / 自定义接入协议的聚合页（取自 `nav.modelConfig.subtitle`）。

给 admin（ops 因常需要看这些配置而置灰可见、点击走 403 说明）。五个子页签（`SettingsView.vue:79`）：`providerTemplates` / `modelCategories` / `protocolAdapters` / `promptTemplates`（企业） / `adapterLifecycle`（企业）。

## 怎么进

- 菜单路径：**系统 → 模型配置**；直达 URL：`/settings/model-config`；
- 各子页 `?sub=` 深链可分享/刷新保持（`SettingsView.vue:15`）；
- 旧 `/settings?tab=providerTemplates|modelCategories|protocolAdapters` 自动映射到此路由（`router/index.ts:219-236`）。

## 怎么用 / 怎么配

- **供应商模板**（providerTemplates）：OSS 组件 `ProviderTemplateManagement`（`SettingsView.vue:120`）；
- **模型分类**（modelCategories）：见 FU-model-categories；
- **模型适配器**（protocolAdapters）：见 FU-protocol-adapters；
- **提示词模板 / 适配器生命周期**：企业视图，一律走 `EnterpriseModuleHost` 从企业 jar 加载（`SettingsView.vue:114,121-122`），OSS 由 `isSubLocked` 过滤（`menu.ts:365-366`）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| ops 点菜单进 403 | 该页仅 admin 可改（ops 置灰可见可点） | 找 admin 代改或提权 |
| 有两个子页签看不到 | 企业专属子页，OSS 不暴露 | 正常形态差异，需企业版 |
| 深链 `?sub=promptTemplates` 回落首个子页 | 企业子页被锁定回退 | `SettingsView.vue:206-217` 设计行为 |
| 旧链接跳错 | `/settings` 已按 tab 拆成 4 个路径 | 用新菜单入口 |

（现场案例待补。）

## 锚点

- **正式名**：模型配置
- **别名/口语**：厂商预设、服务类型、协议适配、模型配置聚合页
- **症状词**：提示词模板看不到、适配器生命周期灰的、ops 点不进去
- **英文**：model config、settings model config

## 起草与审核留痕

- AI 起草（2026-12-16）；子页字段细节见各子功能点单元；
- 关系边：模型配置 —包含→ 模型分类/模型适配器；企业子页 —依赖→ 企业 jar。
