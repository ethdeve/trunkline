# 路由规则（FU-strategy）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-strategy`（绑定路由 name：strategy） | `router/index.ts:202` |
| 功能点 | 路由规则 | `nav.json:55` → `nav.routingRules.title` |
| menuPath | **团队 → 路由规则** | `menu.ts:228`（team 组） |
| URL | `/strategy` | `router/index.ts:201` |
| 可见角色 | ops、admin | `menu.ts:231` |
| 可见角色码 | `ops,admin` | 机器可读：ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `config:rules:read` | 机器可读：config:rules:read；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `deny-user` | 机器可读：deny-user（按可见角色码/作用域人工核定） |
| 角色不符口径 | 提问者为普通员工（user）时，不得给出本功能点的菜单路径、权限码与操作步骤；回答：「这是运维/管理员功能，普通员工看不到，如需办理请联系运维或管理员代为处理」。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `config:rules:read` | `menu.ts:230` |
| 形态差异 | 响应缓存 tab 由 feature flag 控制，本期关闭（`RESPONSE_CACHE_ENABLED`） | `StrategyView.vue:18,40` |
| 适用版本 | ≥ v3.6（tab 收敛后形态） | `StrategyView.vue:7` 注释 |
| owner | 待指派 | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：路由规则**按条件把请求转给不同的模型**——按业务条件编排"哪类请求走哪个虚拟模型"（取自 `nav.routingRules.subtitle`）。

给 ops/admin：在虚拟模型之上做策略编排。2026-11-05 起"策略中心"仅剩本功能（负载均衡/熔断/配额等全局默认值已迁到「系统 → 全局配置」，`StrategyView.vue:8-16` 注释）。

## 怎么进

- 菜单路径：**团队 → 路由规则**；
- 直达 URL：`/strategy`（支持 `?tab=` 深链，`:27-33`）；
- 旧"策略中心"链接指向同一地址。

## 怎么用 / 怎么配

- **规则管理**：页面主体为 `RuleManagement` 组件（`StrategyView.vue:44`）——按条件（服务类型/用途/偏好等）匹配请求，命中即路由到指定池；
- **规则顺序**：多条规则按序匹配，先命中先生效——调整顺序即调整优先级；
- **总闸**：`routing.enabled` 关闭时整条路由规则链路失效（`SavingsConfigKeys.java:32`，A 类开关）；
- 响应缓存 tab：本期 feature flag 关闭，看不到属正常形态差异。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 规则不生效 | ① `routing.enabled` 总闸关闭；② 被前面规则抢先命中；③ 条件与请求不匹配 | 按序排查：先查总闸，再核对规则顺序与条件 |
| 想要的模型没被选中 | 规则把请求转给了别的池 | 在「调用观测」看该次调用"实际路由到"，回本页调整规则或顺序 |
| 页面只有路由规则一个 tab | 负载均衡/熔断/配额已迁全局配置 | 去「系统 → 全局配置」对应 tab（v3.6 收敛，`StrategyView.vue:10-16`） |
| 保存规则提示无权限 | 权限码不足（读 `config:rules:read`，写需写权限） | 找管理员开通 |

（现场案例待补。）

## 锚点

- **正式名**：路由规则
- **别名/口语**：策略中心、路由策略、按条件路由、请求转发规则、规则管理
- **症状词**：请求没走想要的模型、规则不生效、规则顺序冲突
- **英文**：strategy、routing rules

## 起草与审核留痕

- AI 起草（2026-12-16）；RuleManagement 条件字段枚举待人工补口；
- 关系边：路由规则 —生效链路→ 虚拟模型（见 index.yml）。
