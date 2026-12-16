# 测试场（FU-playground）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-playground`（绑定路由 name：playground） | `router/index.ts:145` |
| 功能点 | 测试场 | `nav.json:27` → `nav.playground.title` |
| menuPath | **我的 → 测试场** | `menu.ts:168`（my 组） |
| URL | `/playground` | `router/index.ts:144` |
| 可见角色 | user、ops、admin（需 `ai:playground:use`）；**tab 按角色收敛** | `menu.ts:170`、`PlaygroundView.vue:7-13` |
| 可见角色码 | `user,ops,admin` | 机器可读：user,ops,admin（人工按 menu.ts / permissionMatrix 核定） |
| 权限码(机器可读) | `ai:playground:use` | 机器可读：ai:playground:use；`_` = 无权限码（人工按 menu.ts 核定） |
| 拒绝策略码 | `none` | 机器可读：none（按可见角色码/作用域人工核定） |
| 角色不符口径 | 全员或公开可见，无角色越界风险；按正常口径回答即可，无需拒绝。 | 本文件（读越界兜底文案） |
| 菜单权限码 | `ai:playground:use` | `menu.ts:170` |
| 形态差异 | 员工（user）只见「对话 + 画图」两 tab；向量/重排/语音归 ops/admin | `PlaygroundView.vue:11-13,29` |
| 适用版本 | ≥ v3.5（S3-2 角色收敛后） | `PlaygroundView.vue:10` |
| owner | 待指派（draft 阶段） | — |
| updated | 2026-12-16 | — |
| 面向覆盖 | 是什么/给谁用 · 怎么进 · 怎么用/怎么配 · 出问题怎么办 · 锚点 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：先在这里试一句，确认能用再去工具里配（取自 `nav.playground.subtitle`）——五个能力的调试台合一页（对话/向量/重排/语音/图像，`PlaygroundView.vue:7-9`）。

给所有登录角色（需 `ai:playground:use`）；S3-2 角色收敛：员工只需要「对话+画图」，向量/重排/语音是开发调试工具归 ops/admin（`:11-13`）。收敛只影响可见性，不删组件与路由参数（`:13-14`）。

## 怎么进

- 菜单路径：**我的 → 测试场**；直达 URL：`/playground`（支持 `?tab=` 深链到具体 tab）；
- 从「快速上手」配完工具后过来验证一句。

## 怎么用 / 怎么配

- 五个 tab：`chat`/`embedding`/`rerank`/`audio`/`image`（`TABS`，`:26`）；常驻对话 tab，其余 lazy 按需挂载（`:8-9`）；
- 员工可见 tab：`chat` + `image`（`EMPLOYEE_TABS`，`:29`）；
- 典型用法：选虚拟模型 → 输入一句话 → 看返回，确认密钥/模型/路由都通了，再去工具里配。

## 出问题怎么办

| 现象 | 原因 | 处置 |
|---|---|---|
| 看不到向量/重排/语音 tab | S3-2 角色收敛，这些是 ops/admin 调试工具 | 正常形态差异；员工只用对话/画图 |
| 试了一句报错 | 密钥无效、虚拟模型未就绪或路由规则不通 | 按「调用观测」看该次调用详情；管理员查「状态监控」 |
| 无权限进入 | 缺 `ai:playground:use` | 找管理员开通角色/权限 |
| tab 深链打开是默认 tab | tab 参数不在可见集合内 | 换用可见 tab 的深链 |

（现场案例待补。）

## 锚点

- **正式名**：测试场
- **别名/口语**：试一句、调试台、聊天测试、画个图试试、embedding 调试
- **症状词**：测试失败、试了一句报错、看不到向量 tab
- **英文**：playground、chat test

## 起草与审核留痕

- AI 起草（2026-12-16）；各 tab 内的字段级操作待人工补口；
- 关系边：快速上手 —先后→ 测试场（配完验证）；测试场 —依赖→ 接入管理（模型可用性）。
