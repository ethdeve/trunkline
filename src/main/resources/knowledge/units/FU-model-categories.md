# 模型分类（FU-model-categories）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-model-categories`（绑定路由 name：model-categories） | `router/index.ts:106` |
| 功能点 | 模型分类 | `nav.json:98` → `nav.pages.modelCategories` |
| menuPath | **（非菜单路由）**——承载页在「系统 → 模型配置」的「模型分类」子页签 | `router/index.ts:105-109`、`SettingsView.vue:79` |
| URL | `/model-categories`（独立路由）；`/settings/model-config?sub=modelCategories`（聚合页入口） | `router/index.ts:105`、`ServiceManagement.vue:5` |
| 可见角色 | ops、admin（写需 `config:services:write`） | `router/index.ts:105-109` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 权限码 | 读跟随模型配置页 `system:accounts:manage`；写 `config:services:write` | `menu.ts:283` |
| 形态差异 | 无 | — |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：给已接入的模型打服务类型标签——**同一厂商不同能力的模型分类管理**（chat/embedding/rerank/tts/stt/imgGen 等），是路由与能力匹配的元数据基础。

给 ops/admin：供应商模型接入后按分类登记，能力档案/路由规则/虚拟模型选成员时按分类过滤。

## 怎么进

- 直达 URL：`/model-categories`；
- 聚合入口：**系统 → 模型配置 → 模型分类** 子页签（`SettingsView.vue:79` `modelConfig` 组的 `modelCategories`）；
- 旧 `/settings?tab=providerTemplates` 深链自动映射到新路径（`router/index.ts:213-239`）。

## 怎么用 / 怎么配

- 新增分类：右上「添加服务类型」选未添加的类型；全部加完后按钮禁用并提示（`ServiceManagement.vue:6-15`）；
- 搜索/过滤：按关键字与负载均衡策略筛选（`:19-44`）；
- 分类是**逐模型**的权威口径——供应商级分类仅兜底（见 FU-providers `ProviderConsoleView.vue:844-847`）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 添加按钮灰着 | 所有可用类型都已添加 | 正常；无需重复添加 |
| 模型分类选不到想要的类型 | 该服务类型未在本页添加 | 先在此添加类型，再回接入管理给模型分类 |
| 直进 403 | 权限不足 | 找 admin 开通 |

（现场案例待补。）

## 锚点

- **正式名**：模型分类
- **别名/口语**：服务类型、加分类、配 embedding、哪些模型能画图
- **症状词**：分类选不到、加不了服务类型
- **英文**：model categories、service types

## 起草与审核留痕

- AI 起草（2026-12-16）；分类枚举细节待人工补口；
- 关系边：模型分类 —影响→ 模型能力档案/路由规则（按类型过滤）。
