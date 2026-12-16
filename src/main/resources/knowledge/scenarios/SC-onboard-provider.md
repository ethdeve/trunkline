# SC-onboard-provider：接入新厂商全流程

> 跨功能点操作序列——从零到"员工能调用"，四步走完。命中即整条返回。

## 一句话结论

接新厂商不是只填个 Key：**接厂商（接入管理）→ 建虚拟模型 → 发密钥给员工 → 测试场验证**，前两步没做完，员工侧一定调不通（`ProviderConsoleView.vue:448` 引导卡明示后两步）。

## 标准流程（精细配置路线）

**第 1 步 · 接厂商**：
进入 **团队 → 接入管理**（ops/admin，`config:instances:read`），添加供应商向导：选模板 → 填 Key → 保存后自动触发模型发现（`ProviderConsoleView.vue:827`）。见 FU-providers。

**第 2 步 · 建虚拟模型**：
进入 **团队 → 虚拟模型**，把刚导入的厂商模型编成池；第一个成员是主模型、后面是备模型；可按场景创建（池 + 路由规则）。选成员时参考「模型能力档案」。见 FU-model-pools / FU-model-capabilities。

**第 3 步 · 发密钥**：
进入 **团队 → 全部密钥**，按虚拟模型发放 API Key、设 token 月限额（`security:apikeys:manage`）。员工在「我的密钥」看到并复制。见 FU-all-keys。

**第 4 步 · 验证**：
员工在「测试场」先试一句确认能用，再去「快速上手」把地址与密钥填进常用工具（FU-quickstart）。运维在「调用观测」看实际路由到哪个模型；失败先查「状态监控」。

## 一键路线（快速接入向导）

`/quick-start` 向导可一次完成"选服务商 → 填密钥 → 导入模型 → 自动建分组 + 测试密钥 + 复制 curl"（`router/index.ts:129-135`）——**会实际写入**供应商/模型分组/密钥，属运维配置动作，仅 ops/admin。向导跑完再回「接入管理」做精细化配置（价格/额度/熔断/限流），不要重复建一遍。

## 三个容易踩的坑

1. **价格同步入口灰着**：企业 billing 功能位专属，OSS 社区版展示但禁用（`ProviderConsoleView.vue:490,561`）——正常现象，需企业版 license；
2. **旧 `/models` 链接**：B 套已下线，自动重定向到 `/providers` 并映射 tab（`router/index.ts:83-102`）——别再照旧文档找"价格与额度"tab，已合并进「模型配置」tab；
3. **密钥明文可随时取回**：2026-11 决策后明文加密存储，员工到「我的密钥」点复制即可（调 reveal 接口解密，仅本人）；建完第一时间交给员工确认能用。仅 2026-11-05 前的存量未加密密钥解密失败才提示轮换（见 FU-quickstart / `MyKeysView.vue:189-205`）。

## 关系与出处

- 关联单元：FU-providers → FU-model-pools → FU-all-keys → FU-quickstart；旁路 FU-model-capabilities（选成员参考）；
- 源码依据：`ProviderConsoleView.vue:443-448,595-609,827`、`router/index.ts:129-135,83-102,334-345`；
- 起草留痕：AI 起草 2026-12-16；现场工单中的失败案例待人工补口。
