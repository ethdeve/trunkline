# AI 助手配置键说明（FU-assistant-keys）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-assistant-keys` | `AssistantConfigKeys.java` |
| 功能点 | AI 助手配置键（9 键）语义说明 | `assistant.json` config.keys、`AssistantConfigKeys.java` |
| menuPath | **全局配置 → AI 助手** | `GlobalSettingsView.vue`、`AssistantConfigPanel.vue` |
| URL | `/settings/global?tab=assistant` | `router/index.ts:294` |
| 可见角色 | admin | `AssistantConfigPanel.vue`（`assistant.config.envOnly` 环境变量键仅展示） |
| 可见角色码 | `admin` | 机器可读：admin |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage |
| 拒绝策略码 | `deny-user-ops` | 机器可读：deny-user-ops（非管理员命中即剔除） |
| 角色不符口径 | 提问者不是管理员（user 或 ops）时，不得给出本功能点的键值清单与调整建议；回答：「这是管理员专属配置，仅管理员可查看和修改，请联系系统管理员处理」。 | 本文件（读越界兜底文案） |
| 形态差异 | OSS 与企业形态均存在；`generator-model` 留空时按形态降级 | `AssistantConfigKeys.java:30-46` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派 | — |
| updated | 2026-12-19 | — |
| 面向覆盖 | 每个键的名称 · 语义 · 调整方向 · 生效方式 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：本单元逐键解释「全局配置 → AI 助手」里的 **9 个配置键**——AI 助手用哪个模型、限流多大、输出多长、多久超时。用户问"把某某调整后会有什么影响"时，按本表回答，不确定就说不确定，**禁止编造**。

## 怎么进

- 菜单路径：**全局配置 → AI 助手**（`/settings/global?tab=assistant`）；
- 修改需 admin；第三方 API Key 只能通过环境变量设置（页面上仅展示，AI 不解释其值）。

## 怎么用 / 怎么配（9 键语义表）

当前值以「当前配置」给出的实际值为准；`trunkline.assistant.*` 键热改生效。

| 键 | 名称 | 说明与调整方向 |
|---|---|---|
| `trunkline.assistant.enabled` | **AI 助手总闸** | 关闭后问答与生成入口隐藏、相关接口不可用；状态查询保持可用。只有开/关。 |
| `trunkline.assistant.generator-model` | **生成/问答模型** | AI 助手实际调用的模型，从接入管理已接入的 chat 模型中选择（也可手动输入网关可路由的模型名）；留空按形态降级。 |
| `trunkline.assistant.fallback-model` | **兜底模型** | 生成模型留空时的固定回落模型，同样从接入管理的可用模型中选择。 |
| `trunkline.assistant.rate-limit-per-min` | **每分钟调用上限** | 每位管理员每分钟可发起的 AI 任务数，超出后需等窗口过去。调大→更少限流、成本↑；调小→更省、易触发"操作过于频繁"。 |
| `trunkline.assistant.max-output-tokens` | **生成输出上限** | 画像/草稿生成单次回复的长度上限。调大→更完整但更慢、成本↑；调小→更快更省但易被截断。 |
| `trunkline.assistant.qa-max-output-tokens` | **问答输出上限** | 问答与解释单次回复的长度上限。调整方向同生成上限。 |
| `trunkline.assistant.timeout-seconds` | **调用超时（秒）** | 超过该时间未返回即降级为友好提示，不阻塞页面。调大→更容忍慢模型；调小→更快失败。 |
| `trunkline.assistant.loopback-url` | **自家网关地址** | AI 通过本机网关调用模型；私有化改端口时需同步修改。 |
| `trunkline.assistant.embedding-model` | **语义检索模型** | 留空=不启用语义检索，降级为锚点+字面检索。配置后知识问答启用语义召回。 |

## 出问题怎么办

| 现象 | 处置 |
|---|---|
| AI 助手入口消失 | 检查 `trunkline.assistant.enabled` 是否被关 |
| 问答总是超时提示 | 看 `timeout-seconds` 与 `generator-model` 所选模型的实际延迟 |
| 语义检索不生效 | `embedding-model` 为空即字面检索；要启用需配置 embedding 模型 |

## 锚点

- **正式名**：AI 助手配置键说明
- **别名/口语**：助手配置、AI 助手设置、改它会怎样、调大会怎样
- **键路径别名**（问句里出现任一片段即精确命中本单元）：assistant.enabled、generator-model、fallback-model、rate-limit-per-min、max-output-tokens、qa-max-output-tokens、timeout-seconds、loopback-url、embedding-model
- **中文键名**（正文已加粗，自动进锚点）：AI 助手总闸、生成/问答模型、兜底模型、每分钟调用上限、生成输出上限、问答输出上限、调用超时、自家网关地址、语义检索模型

## 起草与审核留痕

- 起草：AI（2026-12-19），素材来源 `assistant.json` config.keys（9 条人工口径）+ `AssistantConfigKeys.java`（键清单与默认值）。
