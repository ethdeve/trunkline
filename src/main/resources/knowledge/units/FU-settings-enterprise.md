# 企业管理（FU-settings-enterprise）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-settings-enterprise`（绑定路由 name：settings-enterprise） | `router/index.ts:272` |
| 功能点 | 企业管理 | `nav.json:91` → `nav.enterpriseAdmin.title` |
| menuPath | **系统 → 企业管理** | `menu.ts:308`（system 组） |
| URL | `/settings/enterprise`（企业用量总览深链 `/settings/enterprise/usage` 另见 FU-settings-enterprise-usage） | `router/index.ts:271,281` |
| 可见角色 | admin（平台作用域按部署需要） | `menu.ts:311` |
| 可见角色码 | `admin` | 机器可读：admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user-ops` | 机器可读：deny-user-ops（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者不是管理员（user 或 ops）时，不得给出本功能点的菜单路径、配置项与操作步骤；回答：「这是管理员专属配置，仅管理员可查看和修改，请联系系统管理员处理」。 OSS 形态下即使角色匹配也不给企业侧路径与步骤，须诚实说明该功能为企业版专属、当前形态不可用。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `system:accounts:manage` | `menu.ts:310` |
| 形态差异 | **企业专属**（`enterpriseOnly: true`）；社区版灰态锁、手输 URL 被守卫拦回；各块按功能位独立门控 | `menu.ts:312`、`router/index.ts:448-459` |
| 适用版本 | 企业版 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：许可证 / 对账 / Agent 工具 / 安全能力的聚合页（取自 `nav.enterpriseAdmin.subtitle`）。

给企业版管理员；社区版显示灰态锁（可见但不可进入）。聚合页的子块各自按功能位门控——企业版没有对应 jar 时各块显示锁定态（`menu.ts:306-312` 注释）。

## 怎么进

- 菜单路径：**系统 → 企业管理**；直达 URL：`/settings/enterprise`；
- 社区版点击弹升级说明；手输 URL 由 `ENTERPRISE_ONLY_PATHS` 守卫重定向（`router/index.ts:448-459`）。

## 怎么用 / 怎么配

- 子页签（`SettingsView.vue:83`）：`license` / `reconciliation` / `agentTools` / `guardrails` / `alertChannels` / `keyApproval` / `usage`（用量 tab）；
- 企业视图一律 `EnterpriseModuleHost` 从企业 jar 加载（`SettingsView.vue:114,128-133`）；各块按 `settings.enterpriseAlert.*` 提示锁定态（`:153-158`）；
- **用量 tab** 是企业用量总览——与「企业管理」同页，但深链 `/settings/enterprise/usage` 走独立承载壳（`STANDALONE_SUB_BY_PATH`，`SettingsView.vue:110-113`）；见 FU-settings-enterprise-usage。
- **L3 禁区**：license/edition 属 AI 禁区——AI 只解释路径与前置条件，不生成写请求。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 社区版菜单灰着 | 企业专属，OSS 无对应端点 | 正常；需企业版 license |
| 企业版某子块锁着 | 该功能位未解锁/无企业 jar | 检查 license 功能位与部署 |
| 想从用量 tab 进但落到整页 | 深链路径用错 | 用 `/settings/enterprise/usage` 走独立壳 |
| AI 能改 license 吗 | L3 禁区 | 只解释、不代操作 |

（现场案例待补。）

## 锚点

- **正式名**：企业管理
- **别名/口语**：许可证、企业后台、对账、Agent 工具、安全能力
- **症状词**：企业菜单灰的、license 在哪改、对账页找不到
- **英文**：enterprise admin、license、reconciliation

## 起草与审核留痕

- AI 起草（2026-12-16）；企业子页字段不在 OSS 仓，如实标注以企业版为准；
- 关系边：企业管理 —包含→ 企业用量总览；—依赖→ 企业 jar/功能位；租户管理 —影响→ 本页。
