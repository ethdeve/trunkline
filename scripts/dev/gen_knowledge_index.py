#!/usr/bin/env python3
"""从 unit 元数据 + 锚点段 + feature-inventory 重建 index.yml（含关系图与门禁段）。"""
import re
from pathlib import Path

KB = Path(__file__).resolve().parents[2] / "src/main/resources/knowledge"
lines = (KB / "feature-inventory.yml").read_text(encoding="utf-8").splitlines()
start = next(i for i, l in enumerate(lines) if l.strip() == "covered:")
rows = [l for l in lines[start + 1:] if l.lstrip().startswith("- ")][:32]


def field(line, key):
    m = re.search(rf"{key}:\s*([^,}}]+)", line)
    return m.group(1).strip().strip('"') if m else ""


def meta(body, key):
    m = re.search(rf"^\|\s*{re.escape(key)}\s*\|\s*([^|]+?)\s*\|", body, re.M)
    return m.group(1).strip() if m else ""


def anchors(body):
    m = re.search(r"^## 锚点.*?\n(.*?)(?=^## |\Z)", body, re.M | re.S)
    seg = m.group(1) if m else ""
    def item(label):
        n = re.search(rf"\*\*{label}\*\*[：:]\s*(.+)", seg)
        if not n:
            return []
        return [x.strip() for x in re.split(r"[、,，]", n.group(1)) if x.strip()]
    return item("别名/口语") or item("别名") , item("症状词"), item("英文")


out = [
    "# =============================================================================",
    "# T-K 知识库索引清单（白名单 + 锚点 + 关系图）",
    "# =============================================================================",
    "# 显式登记进本清单的知识才对 AI 可见（收录制，非黑名单）。",
    "# 检索：功能点/面向坐标归一 → 锚点精确匹配 → 2-gram 粗排 → 语义向量（可选）",
    "# → 命中主格沿关系边取一跳邻居。",
    "# 元数据闸：缺 menuPath / 角色 / 形态差异 / 面向覆盖清单的单元不予收录。",
    "# menuPath 为人工核对 i18n 显示名的登记值，AI 解释 L3 时按此输出、不得编造。",
    "# 发布闸：status=reviewed 且 owner 非「待指派」才对 AI 可见；draft 仅入库不生效。",
    "# =============================================================================",
    "",
    "schemaVersion: 2",
    "updatedAt: 2026-12-16",
    "visibilityRule: reviewed-only    # draft/may-stale 不进 AI 可见白名单",
    "",
    "# ── 知识单元（FU-<featureId>） ────────────────────────────────────────────────",
    "units:",
]
for line in rows:
    fid, uid, name, domain, menu = (field(line, k) for k in ("featureId", "id", "name", "domain", "menuPath"))
    p = KB / "units" / f"{uid}.md"
    body = p.read_text(encoding="utf-8")
    url_m = re.search(r"`([^`]+)`", meta(body, "URL"))
    url = url_m.group(1) if url_m else meta(body, "URL").split("（")[0].strip()
    # 角色/权限只读机器可读字段，不再从自然语言抽词——
    # 自然语言里"仅平台超管/ops 置灰可见/user 不显示/AUDITOR 可凭"等限定词，
    # 正则无法正确解析（曾把 requireGlobalAdmin 单元误标成 [user,ops,admin]）。
    roles_code = meta(body, "可见角色码").strip("` ")
    if "+" in roles_code:  # admin+globalAdmin — 平台超管作用域限定（+ 避开 Markdown 管道符）
        roles_part, scope = roles_code.split("+", 1)
    else:
        roles_part, scope = roles_code, ""
    roles = [r.strip() for r in roles_part.split(",") if r.strip()]
    if not roles:
        raise SystemExit(f"{uid}: 单元缺「可见角色码」结构化字段，拒绝生成")
    perm_code = meta(body, "权限码(机器可读)").strip("` ")
    perm = "" if perm_code == "_" else perm_code
    if not perm_code:
        raise SystemExit(f"{uid}: 单元缺「权限码(机器可读)」结构化字段，拒绝生成")
    # 读越界：拒绝策略码（与 roles/scope 的一致性由门禁校验），口径文案留在单元正文
    deny = meta(body, "拒绝策略码").strip("` ")
    if deny not in ("none", "deny-user", "deny-user-ops", "deny-non-global-admin", "deny-non-auditor", "l3-path-only"):
        raise SystemExit(f"{uid}: 「拒绝策略码」缺失或非法（{deny!r}），拒绝生成")
    if "角色不符口径" not in body:
        raise SystemExit(f"{uid}: 单元缺「角色不符口径」字段，拒绝生成")
    aliases, symptoms, english = anchors(body)
    out += [
        f"  - id: {uid}",
        f"    file: units/{uid}.md",
        f"    title: {name}",
        f"    menuPath: {menu}",
        f"    url: {url}",
        f"    roles: [{', '.join(roles)}]" if roles else "    roles: []",
    ]
    if scope:
        out.append(f"    scope: {scope}       # 平台超管作用域：租户级 admin/ops 亦不可见")
    if perm:
        out.append(f"    permission: {perm}")
    out.append(f"    denyPolicy: {deny}   # 读越界：召回后按提问者角色/作用域/形态过滤；none=全员可见")
    out += [
        f"    domain: {domain}",
        "    status: draft            # AI 起草待人工审核（reviewed 才对 AI 可见）",
        "    owner: 待指派            # 产品/研发固定人，人工审核时填",
        "    anchors:",
        f"      aliases: [{', '.join(aliases)}]",
        f"      symptoms: [{', '.join(symptoms)}]",
        f"      english: [{', '.join(english)}]",
        "",
    ]
out += [
    "# ── 场景条目（SC-<slug>，跨功能点操作序列） ──────────────────────────────────",
    "scenarios:",
    "  - id: SC-first-steps",
    "    file: scenarios/SC-first-steps.md",
    "    title: 登录后第一步做什么（按角色分叉）",
    "    relatedUnits: [FU-login, FU-setup, FU-overview, FU-team, FU-my-quota, FU-quickstart]",
    "    anchors:",
    "      asks: [登录后先做什么, 进系统第一件事, 刚拿到账号怎么开始, 部署完怎么开始, 登录进来第一步该干啥, 登录后第一步做什么, 我登录进来第一步该干啥]",
    "",
    "  - id: SC-onboard-provider",
    "    file: scenarios/SC-onboard-provider.md",
    "    title: 接入新厂商全流程",
    "    relatedUnits: [FU-providers, FU-model-pools, FU-all-keys, FU-quick-start]",
    "    anchors:",
    "      asks: [怎么接一家新厂商, 接入新模型全流程, 从零接入供应商, 新增厂商步骤, 怎么添加一家厂商的模型, 添加一家厂商, 怎么添加厂商]",
    "",
    "# ── 多义锚点消歧（同一锚点命中多个单元时的归一层规则） ─────────────────────",
    "# 锚点「协议适配」「服务类型」跨单元登记，归一到功能点坐标时按下列规则择主格。",
    "ambiguousAnchors:",
    "  - { anchor: 协议适配, primary: FU-protocol-adapters, fallback: FU-settings-model-config,",
    "      rule: 问「配协议/适配器怎么用」→适配器功能点；问「在哪个菜单找协议适配」→模型配置聚合页子页签, source: SettingsView.vue:79 }",
    "  - { anchor: 服务类型, primary: FU-model-categories, fallback: FU-settings-model-config,",
    "      rule: 问「服务类型分类/有哪些」→模型分类；问「在哪配服务类型」→模型配置聚合页, source: SettingsView.vue:79 }",
    "  - { anchor: 额度, primary: FU-my-quota, fallback: FU-quota,",
    "      rule: user 问「我的额度/还剩多少」→我的额度（自助）；ops/admin 问「配额怎么配/账本」→用量配额（管理员侧）。两者同名不同功能、不同角色, source: MyQuotaView.vue:16-19 / StrategyView.vue:10-12 }",
    "  - { anchor: 快速上手, primary: FU-quickstart, fallback: FU-quick-start,",
    "      rule: employee 问「怎么把密钥配到工具」→快速上手（只读引导）；ops/admin 问「一键接入/自动配模型」→快速接入向导（实际写入）。两者名字相近但角色与副作用不同, source: router/index.ts:327,130 }",
    "",
    "# ── 关系图（边也是知识；命中主格后取一跳邻居） ───────────────────────────────",
    "# 端点：FU-<featureId>=已登记单元；EXT-=企业/外部能力锚点；CFG-=配置键锚点（非 FU，走词表检索）",
    "# 边类型固定五种：影响 / 前置依赖 / 生效链路 / 互斥 / 先后",
    "relations:",
    "  - { from: FU-providers,            edge: 前置依赖, to: FU-model-pools,            why: 接完厂商才能按场景建虚拟模型（引导卡明示后两步）, source: ProviderConsoleView.vue:448 }",
    "  - { from: FU-model-pools,          edge: 前置依赖, to: FU-all-keys,              why: 密钥按虚拟模型发放，模型就绪才能发密钥给员工, source: ProviderConsoleView.vue:609 }",
    "  - { from: FU-providers,            edge: 前置依赖, to: EXT-billing-feature,      why: 价格同步入口企业形态才有，社区版空位（展示但禁用）, source: ProviderConsoleView.vue:490,561 }",
    "  - { from: FU-protocol-adapters,    edge: 影响,     to: FU-providers,             why: 协议适配是接入的补充维度；两者都完成后模型才可用, source: AdapterWizard.vue:8-13 }",
    "  - { from: FU-quick-start,          edge: 先后,     to: FU-providers,             why: 向导一键写入（厂商+分组+密钥）后，精细化配置回到接入管理页, source: router/index.ts:129-135 }",
    "  - { from: FU-model-pools,          edge: 前置依赖, to: FU-model-capabilities,    why: 配池选成员时以画像作为能力/延迟参考数据, source: nav.json:45-48 }",
    "  - { from: FU-strategy,             edge: 生效链路, to: FU-model-pools,           why: 规则把请求按条件转给虚拟模型；routing.enabled 关闭时整条规则链路失效, source: SavingsConfigKeys.java:32 }",
    "  - { from: FU-settings-global,      edge: 影响,     to: FU-model-pools,           why: 负载均衡默认策略/熔断阈值是池内成员切换的兜底口径, source: GlobalSettingsView.vue:26-43 }",
    "  - { from: FU-settings-global,      edge: 生效链路, to: CFG-savings-keys,         why: savings tab 承载 46 键中的治理开关；A 类以 Redis 为事实源、广播加速, source: GlobalSettingsView.vue:55-61 }",
    "  - { from: FU-settings-global,      edge: 前置依赖, to: EXT-billing-feature,      why: 其他 tab 高级计价企业专属：OSS 形态开关展示但禁用（灰度锁）, source: MiscSettings.vue:34-46 }",
    "  - { from: FU-observability,        edge: 影响,     to: FU-status-monitoring,     why: 观测看「谁调了什么」，状态监控看「现在什么坏了」——排障两页配合, source: ObserveView.vue:23-25 设计注释 }",
    "  - { from: FU-my-quota,             edge: 前置依赖, to: FU-all-keys,              why: 额度上限口径来自密钥的 token 限额折算，两处数字必须自洽, source: MyQuotaView.vue:16-19 注释 }",
    "  - { from: FU-team,                 edge: 先后,     to: FU-login,                 why: 登录后按角色分叉落地（超管→总览，租户 admin/ops→团队，员工→我的额度）, source: landing.ts:18-27 }",
    "  - { from: CFG-capability-floor.enabled, edge: 影响, to: FU-model-capabilities,   why: 能力下限开启但画像库为空时 S1 下限实际不生效（A4 巡检规则同源）, source: 方案 T-A4 巡检表 }",
    "  - { from: FU-my-keys,              edge: 影响,     to: FU-quickstart,            why: 快速上手页只展示密钥前缀，明文到我的密钥点复制取回（reveal 接口）, source: MyKeysView.vue:189-205 }",
    "  - { from: FU-my-bills,             edge: 前置依赖, to: FU-providers,             why: 账单按厂商模型名计价，单价来自接入管理的模型配置表, source: MyBillsView.vue:16-18 }",
    "  - { from: FU-playground,           edge: 先后,     to: FU-quickstart,            why: 快速上手配完工具后到测试场试一句验证, source: nav.quickstart/playground.subtitle }",
    "  - { from: FU-settings-model-config, edge: 影响, to: FU-model-categories,      why: 模型配置聚合页承载模型分类子页签, source: SettingsView.vue:79 }",
    "  - { from: FU-settings-model-config, edge: 影响, to: FU-protocol-adapters,      why: 模型配置聚合页承载模型适配器子页签, source: SettingsView.vue:79 }",
    "  - { from: FU-settings-enterprise,  edge: 影响,     to: FU-settings-enterprise-usage, why: 企业用量总览作为企业管理页的用量 tab / 独立承载路由, source: SettingsView.vue:110-113 }",
    "  - { from: FU-settings-tenants,     edge: 前置依赖, to: EXT-billing-feature,      why: 租户管理为企业专属模块，社区版灰态锁, source: menu.ts:300-301 }",
    "  - { from: FU-forbidden,            edge: 影响,     to: FU-settings-accounts,     why: 撞墙页复制申请文本找管理员开权限，账号在账号管理页配, source: ForbiddenView.vue:17-24 }",
    "  - { from: FU-quota,                edge: 影响,     to: FU-my-quota,              why: 全局配额账本与员工密钥 token 限额是两层口径, source: StrategyView.vue:10-12 注释 }",
    "  - { from: FU-docs,                 edge: 影响,     to: FU-settings-global,       why: 各页 help-link 指到内置帮助文档对应章节（如全局配置）, source: GlobalSettingsView.vue:9 }",
    "  - { from: FU-setup,                edge: 前置依赖, to: FU-login,                 why: 未创建管理员时任意路由引导到 /init，初始化完成后回登录页, source: router/index.ts:411-430 }",
    "  - { from: FU-guide,                edge: 先后,     to: FU-quick-start,           why: 接入指南的ops/admin CTA 进入一键向导，员工只见只读正文, source: GuideView.vue:19-39 }",
    "  - { from: FU-observe,              edge: 先后,     to: FU-observability,         why: 旧 /observe 入口内容与调用观测相同，主入口已收敛到 observability, source: router/index.ts:171-177 }",
    "  - { from: FU-keys,                 edge: 先后,     to: FU-all-keys,              why: /keys 与 /all-keys 同一视图、同一权限（P0-K 统一派生）, source: menu.ts:238-241 }",
    "  - { from: FU-overview,             edge: 先后,     to: FU-team,                  why: 平台超管第一屏落总览、租户 admin/ops 落团队用量（角色分叉）, source: landing.ts:18-27 }",
    "  - { from: FU-settings-audit-versions, edge: 前置依赖, to: FU-settings-global,     why: 配置变更产生版本记录、操作落审计日志（AI 问答按 action 过滤）, source: VersionManagement.vue:4-10 }",
    "",
    "# ── 覆盖率门禁锚定（check_knowledge_coverage.py 消费） ───────────────────────",
    "coverageGate:",
    "  domains: [接入与模型, 路由与策略, 密钥与安全, 观测与用量, 员工自助, 系统与账号]",
    "  requiredFaces: [是什么/给谁用, 怎么进, 怎么用/怎么配, 出问题怎么办, 锚点]",
    "  scenariosMin: 2",
    "  faultPatternsMin: 4      # 4 类高频排障各 ≥1 条处置（menu 缺失/无权限/灰态锁/功能失败）",
    "  minUnits: 32             # 功能点全集全量覆盖",
    "  plannedTimeoutDays: 7    # 新功能点合码后 7 天内必须铺单元，否则门禁阻断",
]

(KB / "index.yml").write_text("\n".join(out), encoding="utf-8")
print(f"[gen] units={len(rows)} written to index.yml head (scenarios included)")
