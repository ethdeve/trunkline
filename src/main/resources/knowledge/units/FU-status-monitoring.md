# 状态监控（FU-status-monitoring）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-status-monitoring`（绑定路由 name：settings-monitoring） | `router/index.ts:260` |
| 功能点 | 状态监控 | `nav.json:67` → `nav.statusMonitoring.title` |
| menuPath | **团队 → 状态监控** | `menu.ts:258`（team 组） |
| URL | `/settings/monitoring` | `router/index.ts:259` |
| 可见角色 | ops、admin | `menu.ts:261` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `monitoring:tokenusage:read` | 机器可读：monitoring:tokenusage:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `monitoring:tokenusage:read` | `menu.ts:260` |
| 形态差异 | 「安全态势」子页为企业功能位门控（B6，页面内显示锁定态） | `SettingsView.vue:14-15`、`menu.ts:372-381`（ENTERPRISE_ONLY_SUBS） |
| 适用版本 | ≥ v3.5（四组菜单改造） | — |
| owner | 待指派 | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：状态监控回答**"现在有什么坏了、哪些模型被暂时停用"**（取自 `nav.statusMonitoring.subtitle`）。

给 ops/admin：排障时先来这里看系统健康，再去「调用观测」定位具体调用。

## 怎么进

- 菜单路径：**团队 → 状态监控**；
- 直达 URL：`/settings/monitoring`；
- 页内子页签由 URL `?sub=` 定位，刷新/分享不丢上下文（`SettingsView.vue:15`）。

## 怎么用 / 怎么配

页内四个子页签（`SettingsView.vue:81`、组件映射 `:124-131`）：

| 子页 | 用途 |
|---|---|
| 持久化（persistence） | 状态持久化/账本后端状态 |
| 应急动作（emergency） | `EmergencyActionsPanel`——kill-switch 级应急操作入口（L3：AI 只解释不代操作） |
| 告警中心（alerts） | `AlertCenterPanel`——当前告警 |
| 安全态势（securityDashboard） | 企业 B6 功能位门控；OSS 显示锁定态（`:14-15`、`menu.ts:372-381`） |

- 「审计与版本」「模型配置」等分组共用同一 `SettingsView` 外壳，本路由由 `defaultGroup: 'monitoring'` 锁定分组（`router/index.ts:262`）；
- 只有一个子页签的分组（账号管理）不出页签栏，本分组有四个子页签则展示。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 某模型被停用 | 连续出错触发熔断（阈值在「全局配置 → 熔断阈值」） | 属保护行为；先排模型/厂商故障，恢复后再观察自动恢复状态 |
| 告警太多了 | 告警规则/阈值过敏感 | 到「告警中心」核对告警项与阈值；结合「团队用量」看是否真有异常流量 |
| 安全态势子页锁着 | 企业 B6 功能位未解锁（OSS 无此能力） | 正常形态差异，需企业版 license |
| 想紧急停掉全部流量 | kill-switch 属 L3 禁区 | 由有权限的管理员在「应急动作」子页人工操作；AI 只解释路径，不代操作 |

（现场案例待补。）

## 锚点

- **正式名**：状态监控
- **别名/口语**：服务健康、熔断状态、哪个模型挂了、被停用的模型、持久化状态、告警
- **症状词**：模型老报错被熔断、服务状态红、想恢复被停用的模型、告警太多
- **英文**：status monitoring、health

## 起草与审核留痕

- AI 起草（2026-12-16）；各子页字段级细节待人工补口；
- 关系边：调用观测 依赖 本功能点（排障配合）；应急动作属 L3，解释口径按方案 §6.1。
