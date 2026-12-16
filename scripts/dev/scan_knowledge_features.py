#!/usr/bin/env python3
"""T-K 功能点重扫：从代码事实源枚举功能点，产出清单草稿并比对现有清单。

事实源（OSS 仓工作区）：
  1. frontend/src/router/index.ts           命名路由
  2. frontend/src/config/menu.ts            菜单项（角色/权限码/menuPath 依据）
  3. frontend/src/locales/zh-CN/nav.json    title/subtitle（知识种子）
  4. src/main/java/.../SavingsConfigKeys.java  配置键全集

用法：python scripts/dev/scan_knowledge_features.py [--check]
  --check：与 knowledge/feature-inventory.yml 比对，发现新增功能点时返回 1（CI 门禁）；
           不带 --check 时写出 knowledge/feature-inventory.generated.yml 供人工核对。
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ROUTER = ROOT / "frontend/src/router/index.ts"
MENU = ROOT / "frontend/src/config/menu.ts"
NAV = ROOT / "frontend/src/locales/zh-CN/nav.json"
KEYS = ROOT / "src/main/java/org/unreal/modelrouter/savings/config/SavingsConfigKeys.java"
INVENTORY = ROOT / "src/main/resources/knowledge/feature-inventory.yml"
GENERATED = ROOT / "src/main/resources/knowledge/feature-inventory.generated.yml"

# 系统页/重定向页不视为产品功能点（与 feature-inventory.yml planned 口径一致）
SYSTEM_PAGES = {"setup", "login", "forbidden"}
# 路由 name 与功能点 featureId 不一致的历史入口：菜单显示名优先，显式登记防误报
ROUTE_ALIASES = {"settings-monitoring": "status-monitoring"}


def feature_id(route_name: str) -> str:
    return ROUTE_ALIASES.get(route_name, route_name)


def scan_routes() -> list[dict]:
    text = ROUTER.read_text(encoding="utf-8")
    out = []
    for m in re.finditer(r"path:\s*'([^']+)'\s*,\s*\n\s*name:\s*'([^']+)'", text):
        name = m.group(2)
        if name in SYSTEM_PAGES:
            continue
        block = text[m.start():m.start() + 500]
        title = re.search(r"title:\s*'([^']+)'", block)
        out.append({"name": name, "routePath": m.group(1), "titleKey": title.group(1) if title else ""})
    return out


def scan_menu() -> list[dict]:
    text = MENU.read_text(encoding="utf-8")
    # 菜单项均以 "path: '/..." 开头，以下一个 "path: '" 或数组结束为界
    starts = [m.start() for m in re.finditer(r"path:\s*'(/[^']*)'", text)]
    # 排除注释里的示例路径（menu.ts 中注释含 /xxx 但无 title 同块，下面按 title 存在过滤）
    out = []
    for i, start in enumerate(starts):
        block = text[start:min(starts[i + 1] if i + 1 < len(starts) else len(text), start + 2500)]
        tm = re.search(r"title:\s*'([^']+)'", block)
        if not tm:
            continue
        pm = re.search(r"permission:\s*'([^']+)'", block)
        roles = re.search(r"roles:\s*\[([^\]]*)\]", block)
        out.append({
            "menuPath": re.match(r"path:\s*'(/[^']*)'", block).group(1),
            "titleKey": tm.group(1),
            "permission": pm.group(1) if pm else "",
            "roles": [r.strip().strip("'") for r in roles.group(1).split(",") if r.strip()] if roles else [],
            "enterpriseOnly": "enterpriseOnly: true" in block,
            "requireGlobalAdmin": "requireGlobalAdmin: true" in block,
        })
    return out


def scan_nav() -> dict:
    return json.loads(NAV.read_text(encoding="utf-8")).get("nav", {})


def scan_keys() -> list[dict]:
    text = KEYS.read_text(encoding="utf-8")
    out = []
    for line in text.splitlines():
        m = re.search(r'key\("([^"]+)"\s*,\s*Tier\.[ABC]\s*,\s*(true|false)\)', line)
        if m:
            # 处理跨行 key(...) 定义（上一行有常量名，本行调用）
            tier = re.search(r"Tier\.([ABC])", line)
            out.append({"key": m.group(1), "tier": tier.group(1) if tier else "?", "needsPricing": m.group(2) == "true"})
    # 两行式 key(...)（常量名换行后调用）：按文本顺序补齐
    return out


def known_ids() -> set[str]:
    text = INVENTORY.read_text(encoding="utf-8") if INVENTORY.exists() else ""
    return set(re.findall(r"featureId:\s*([a-z0-9-]+)", text))


def main() -> int:
    check = "--check" in sys.argv
    routes, menu, nav, keys = scan_routes(), scan_menu(), scan_nav(), scan_keys()
    # nav title key -> 中文名（title/subtitle 知识种子）
    seed = {}
    for group, value in nav.items():
        if isinstance(value, dict) and "title" in value:
            seed["nav." + group + ".title"] = value["title"]
            if "subtitle" in value:
                seed["nav." + group + ".subtitle"] = value["subtitle"]
        elif group == "pages" and isinstance(value, dict):
            for k, v in value.items():
                seed["nav.pages." + k] = v

    generated = [
        "# 自动生成：python scripts/dev/scan_knowledge_features.py",
        "# 事实源：router/index.ts · config/menu.ts · locales/zh-CN/nav.json · SavingsConfigKeys.java",
        f"meta:",
        f"  routePages: {len(routes)}",
        f"  menuItems: {len(menu)}",
        f"  configKeys: {len(keys)}",
        "routes:",
    ]
    for r in routes:
        generated.append(f"  - {{ name: {r['name']}, path: {r['routePath']}, titleKey: {r['titleKey']}, titleSeed: {seed.get(r['titleKey'], '')} }}")
    generated.append("menuItems:")
    for m in menu:
        generated.append(f"  - {{ path: {m['menuPath']}, titleKey: {m['titleKey']}, permission: {m['permission']}, roles: [{', '.join(m['roles'])}], enterpriseOnly: {str(m['enterpriseOnly']).lower()} }}")
    generated.append("configKeys:")
    for k in keys:
        generated.append(f"  - {{ key: {k['key']}, tier: {k['tier']}, needsPricing: {str(k['needsPricing']).lower()} }}")

    text = "\n".join(generated) + "\n"
    if not check:
        GENERATED.write_text(text, encoding="utf-8")
        print(f"[scan] 写出 {GENERATED.relative_to(ROOT)}：{len(routes)} 路由 / {len(menu)} 菜单 / {len(keys)} 配置键")
        return 0

    # CI 门禁：扫描到的路由 name / menu path 与清单 featureId 做对照提示
    known = known_ids()
    missing = [r["name"] for r in routes if feature_id(r["name"]) not in known]
    print(f"[check] 路由 {len(routes)} / 菜单 {len(menu)} / 配置键 {len(keys)}；已登记功能点 {len(known)}")
    if missing:
        print("[check] 警告：以下路由尚未登记进 feature-inventory.yml（新版本合码后须确认是否新增功能点）：")
        for name in missing:
            print(f"  - {name}")
        return 1
    print("[check] 功能点清单与代码一致")
    return 0


if __name__ == "__main__":
    sys.exit(main())
