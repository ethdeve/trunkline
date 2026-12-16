# 快速接入向导（FU-quick-start）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-quick-start`（绑定路由 name：quick-start） | `router/index.ts:131` |
| 功能点 | 快速接入向导 | `nav.json:100` → `nav.pages.quickStartWizard` |
| menuPath | **（非菜单路由）**——入口在「接入管理」页与「接入指南」顶栏 CTA；ops/admin 专属 | `router/index.ts:129-135`、`GuideView.vue:15-25` |
| URL | `/quick-start` | `router/index.ts:130` |
| 可见角色 | ops、admin（**会实际写入**供应商/模型分组/调用密钥） | `router/index.ts:133-135` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `_` | 机器可读：_；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 权限码 | 路由 `roles: ['ops','admin']`；后端对应端点均为 OPS | `GuideView.vue:22-24` |
| 形态差异 | 无（用户侧只见只读指南，不出现此入口） | `GuideView.vue:17-24` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：一键式接入——**选服务商 → 填密钥 → 导入模型 → 自动建分组+测试密钥+复制 curl**（`router/index.ts:129` 注释）。

给 ops/admin：**会实际写入**供应商/模型分组/调用密钥，属运维配置动作。普通用户只看到只读「接入指南」正文（怎么拿密钥、怎么在工具里填），不该看到这个入口（`GuideView.vue:19-24`）。

## 怎么进

- 直达 URL：`/quick-start`（无菜单项）；
- 「接入指南」页顶部 CTA（仅 ops/admin 可见，`GuideView.vue:31-39`）；
- user 直访由路由守卫按 `meta.roles` 拦到 `/403`（`router/index.ts:134`）。

## 怎么用 / 怎么配

四步（`QuickStartWizard.vue:29` `STEPS = ['provider','key','import','done']`）：
1. **provider**：选服务商预设 → 填 Key；
2. **key**：配置调用密钥；
3. **import**：自动发现并批量导入模型 → 自动建模型分组（`batchAddProviderModels`、`createPool`，`:14-18`）；
4. **done**：生成测试密钥 + 复制 curl 命令。

- 不支持的类型（如 videoGen）排除在向导之外（`UNSUPPORTED_TYPES`，`:30`）；
- 向导写入的内容可在「接入管理」「虚拟模型」「全部密钥」三页继续精细调整——完整链条见 **SC-onboard-provider**。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 普通员工看不到入口 | 向导会写配置，ops/admin 专属 | 正常；员工用只读「接入指南」自助拿密钥 |
| 导入模型失败 | 服务商 Key 无效/端点不通 | 回第一步核对 Key；或到「接入管理」单独配厂商 |
| 某类型模型不出现在向导里 | `videoGen` 等类型暂不支持向导 | 到「接入管理」手动添加该模型 |
| 直访被拦到 403 | 角色不足 | 找管理员给 ops/admin 角色 |

（现场案例待补。）

## 锚点

- **正式名**：快速接入向导
- **别名/口语**：一键接入、向导接入、快速导入模型、自动生成 curl、让 AI 帮我接入、自动配好模型、AI 自动接入
- **症状词**：向导导不进模型、一键配置失败、看不到快速接入入口、能不能自动配好
- **英文**：quick start wizard

## 起草与审核留痕

- AI 起草（2026-12-16）；向导字段级细节待人工补口；
- 关系边：快速接入向导 —先后→ 接入管理（一键配置后回精细页）。
