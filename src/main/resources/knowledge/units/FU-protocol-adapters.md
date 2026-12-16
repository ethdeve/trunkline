# 模型适配器（FU-protocol-adapters）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-protocol-adapters`（绑定路由 name：protocol-adapters） | `router/index.ts:139` |
| 功能点 | 模型适配器（协议适配） | `nav.json:101` → `nav.pages.protocolAdapters` |
| menuPath | **系统 → 模型配置 → 模型适配器** 子页签；独立路由 `/protocol-adapters` 由接入管理引导进入 | `SettingsView.vue:79`、`router/index.ts:138-142` |
| URL | `/protocol-adapters`；`/settings/model-config?sub=protocolAdapters` | `router/index.ts:138` |
| 可见角色 | ops、admin | `menu.ts:281-289`（模型配置组） |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 权限码 | `system:accounts:manage`（ops 置灰可见） | `menu.ts:283` |
| 形态差异 | 内置适配器（builtin）与配置驱动适配器（configDriven）两类；生命周期管理为企业子页 | `AdapterManagement.vue:22-28`、`menu.ts:365-366` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：自定义接入协议——当标准服务商模板不适用时，用四步向导配一套自定义端点/协议（`nav.pages.protocolAdapters` + `AdapterWizard.vue:8-13`）。

给 ops/admin：是「接入管理」标准厂商接入的补充维度，两者都完成后模型才可用。

## 怎么进

- 直达 URL：`/protocol-adapters`；聚合入口：**系统 → 模型配置 → 模型适配器**；
- 从「接入管理」相关入口引导进入（FU-providers 关系边）。

## 怎么用 / 怎么配

- 新建适配器 → 四步向导（`AdapterWizard.vue:8-13`）：**选方式 → 基本配置 → 高级配置 → 测试连接**；
- 列表展示：名称、方言（dialect）、类型（builtin/configDriven）、能力标签（chat/embedding/rerank/tts/stt/imgGen，`AdapterManagement.vue:16-42`）；
- 生命周期管理子页（`adapterLifecycle`）企业形态随企业 jar 交付，OSS 不暴露入口（`menu.ts:365-366`）。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 测试连接失败 | 端点/密钥/协议参数填错 | 回到"高级配置"核对；用「测试场」验证端点可达 |
| 能力标签不全 | 适配器声明的能力与实际不符 | 回向导"基本配置"补齐能力声明 |
| 看不到生命周期子页 | 企业子页，OSS 不暴露 | 正常形态差异，需企业版 |
| 想改内置适配器 | builtin 不可改 | 只能改配置驱动型；内置用内置能力 |

（现场案例待补。）

## 锚点

- **正式名**：模型适配器
- **别名/口语**：协议适配、自定义协议、自定义端点、接私有模型、适配器
- **症状词**：测试连接失败、协议对不上、内置适配器改不了
- **英文**：protocol adapters、adapter wizard

## 起草与审核留痕

- AI 起草（2026-12-16）；向导字段级细节待人工补口；
- 关系边：模型适配器 —前置依赖→ 接入管理（补充维度）；生命周期管理端点为企业专属。
