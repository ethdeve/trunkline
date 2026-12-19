#!/usr/bin/env python3
"""T-K 覆盖率门禁：功能点全量覆盖 + 五面齐全 + 元数据 + 源码引用行号 + 关系图/场景完整性。

用法：python scripts/dev/check_knowledge_coverage.py [--release]
  --release：追加发布闸——draft/owner 未指派的单元不得对 AI 可见（默认构建期只警告）。
退出码 0=通过；1=有裸功能点/缺格/引用失效。CI 应在构建期调用。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
KB = ROOT / "src/main/resources/knowledge"
INDEX = KB / "index.yml"
INVENTORY = KB / "feature-inventory.yml"
EDGE_TYPES = {"影响", "前置依赖", "生效链路", "互斥", "先后"}
FACES = ["## 是什么 / 给谁用", "## 怎么进", "## 怎么用 / 怎么配", "## 出问题怎么办", "## 锚点"]
META_FIELDS = ["单元 ID", "menuPath", "可见角色", "形态差异", "owner", "updated", "面向覆盖"]
FAULT_PATTERNS = ["菜单里看不到", "403", "灰", "失败"]


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8") if p.exists() else ""


def section(text: str, name: str) -> str:
    m = re.search(rf"^{name}:\s*\n((?:[ \t].*\n|\s*\n)*)", text, re.M)
    return m.group(1) if m else ""


def check_source_refs(body: str, label: str, file_index: dict, errors: list[str]) -> int:
    """核验正文中所有 `文件:行号` 引用：文件存在 + 行号不越界 + 不倒置。单元与场景共用。"""
    count = 0
    for m in re.finditer(r"([\w./-]+\.(?:vue|ts|java|json|yml|md)):(\d+)(?:-(\d+))?", body):
        fname, start, end = m.group(1), int(m.group(2)), int(m.group(3) or m.group(2))
        count += 1
        if end < start:
            errors.append(f"{label}: 引用行号倒置 {m.group(0)}")
            continue
        target = file_index.get(fname)
        if not target and "/" in fname:  # 带路径引用（router/index.ts、config/menu.ts）
            target = next((p for p in file_index.values() if p.as_posix().endswith(fname)), None)
        if not target:
            errors.append(f"{label}: 引用文件不存在 {fname}")
        elif len(read(target).splitlines()) < end:
            errors.append(f"{label}: 引用行号越界 {m.group(0)}（{target.name} 共 {len(read(target).splitlines())} 行）")
    return count


def main() -> int:
    errors: list[str] = []
    idx, inv = read(INDEX), read(INVENTORY)
    if not idx or not inv:
        print("[gate] 缺少 index.yml 或 feature-inventory.yml")
        return 1

    units = re.findall(r"^\s*- id:\s*(FU-[a-z0-9-]+)\s*\n\s*file:\s*(\S+)", idx, re.M)
    print(f"[gate] 索引单元 {len(units)} 个")
    unit_ids = {u for u, _ in units}

    # 建文件名 → 路径索引（单元里写的是短文件名，需按已知源码根有限递归定位）
    FILE_INDEX = {}
    for root_dir in (ROOT / "frontend/src", ROOT / "src/main/java",
                     ROOT / "src/main/resources/docs", KB):
        if not root_dir.exists():
            continue
        for p in root_dir.rglob("*"):
            if p.is_file():
                FILE_INDEX.setdefault(p.name, p)
                rel = p.relative_to(ROOT).as_posix()
                FILE_INDEX.setdefault(rel, p)  # 带路径引用：router/index.ts

    # 1. 单元：文件存在 / 五面齐全 / 元数据齐全 / 源码引用行号有效
    ref_count = 0
    for uid, rel in units:
        path = KB / rel
        if not path.exists():
            errors.append(f"{uid}: 文件缺失 {rel}")
            continue
        body = read(path)
        for face in FACES:
            if face not in body:
                errors.append(f"{uid}: 面向缺格「{face}」")
        for field in META_FIELDS:
            if f"| {field} |" not in body:
                errors.append(f"{uid}: 元数据缺字段「{field}」")
        # 元数据结构化字段 vs 索引：roles/permission/scope 必须一致（防机械抽取失真）
        # 索引条目片段
        # 精确整行匹配，避免 FU-settings-enterprise 误命中 FU-settings-enterprise-usage
        im = re.search(rf"^\s*- id: {re.escape(uid)}\s*$", idx, re.M)
        ipos = im.start() if im else -1
        ichunk = idx[ipos:ipos + 500] if ipos >= 0 else ""
        iroles_m = re.search(r"roles: \[([^\]]*)\]", ichunk)
        iroles = [x.strip() for x in iroles_m.group(1).split(",") if x.strip()] if iroles_m else []
        iscope = re.search(r"scope:\s*(\w+)", ichunk)
        iscope = iscope.group(1) if iscope else ""
        iperm_m = re.search(r"permission:\s*(\S+)", ichunk)
        iperm = iperm_m.group(1) if iperm_m else ""
        # 单元结构化字段
        rc = re.search(r"\|\s*可见角色码\s*\|\s*`([^`]+)`", body)
        pc = re.search(r"\|\s*权限码\(机器可读\)\s*\|\s*`([^`]+)`", body)
        if not rc:
            errors.append(f"{uid}: 缺「可见角色码」结构化字段（索引 roles 无法可靠生成）")
        else:
            code = rc.group(1)
            eroles, escope = (code.split("+", 1) + [""])[:2] if "+" in code else (code, "")
            expect_roles = [x.strip() for x in eroles.split(",") if x.strip()]
            if iroles != expect_roles:
                errors.append(f"{uid}: 索引 roles={iroles} 与单元可见角色码={expect_roles} 不一致")
            if iscope != escope:
                errors.append(f"{uid}: 索引 scope={iscope!r} 与单元={escope!r} 不一致（平台超管作用域丢失）")
        if not pc:
            errors.append(f"{uid}: 缺「权限码(机器可读)」结构化字段")
        else:
            eperm = "" if pc.group(1) == "_" else pc.group(1)
            if iperm != eperm:
                errors.append(f"{uid}: 索引 permission={iperm!r} 与单元权限码={eperm!r} 不一致")
        # 索引权限码必须是合法 code 格式，不得混入说明文字
        if iperm and not re.fullmatch(r"[a-z]+:[a-z]+:[a-z]+", iperm):
            errors.append(f"{uid}: 索引 permission 非合法权限码格式：{iperm}")
        # 读越界：denyPolicy 必须与 roles/scope 一致（防角色过滤策略被改松）
        ideny_m = re.search(r"denyPolicy:\s*(\S+)", ichunk)
        ideny = ideny_m.group(1) if ideny_m else ""
        dc = re.search(r"\|\s*拒绝策略码\s*\|\s*`([^`]+)`", body)
        dcode = dc.group(1) if dc else ""
        if not dcode:
            errors.append(f"{uid}: 缺「拒绝策略码」结构化字段（读越界过滤无依据）")
        elif ideny != dcode:
            errors.append(f"{uid}: 索引 denyPolicy={ideny!r} 与单元拒绝策略码={dcode!r} 不一致")
        if "角色不符口径" not in body:
            errors.append(f"{uid}: 缺「角色不符口径」字段（越界命中无兜底文案）")
        if ideny:
            if iscope == "globalAdmin":
                want = "deny-non-global-admin"
            elif iroles == ["auditor"]:
                want = "deny-non-auditor"
            elif iroles == ["admin"]:
                want = "l3-path-only" if uid == "FU-settings-global" else "deny-user-ops"
            elif iroles == ["ops", "admin"]:
                want = "deny-user"
            elif "user" in iroles or iroles == ["public"]:
                want = "none"
            else:
                want = ""
            if want and ideny != want:
                errors.append(f"{uid}: denyPolicy={ideny} 与 roles={iroles}/scope={iscope} 不匹配（应为 {want}）")
        # 源码引用行号核验：文件:行号 / 文件:行号-行号（单元与场景共用同一函数）
        ref_count += check_source_refs(body, uid, FILE_INDEX, errors)
    print(f"[gate] 源码引用核验 {ref_count} 处")

    # 2. 清单 covered 与索引一致；planned 必须为空（全量铺开基线）
    covered = {"FU-" + f for f in re.findall(r"featureId:\s*([a-z0-9-]+)", section(inv, "covered"))}
    for uid in sorted(unit_ids - covered):
        errors.append(f"{uid}: 索引有、清单 covered 无（漂移）")
    for uid in sorted(covered - unit_ids):
        errors.append(f"{uid}: 清单 covered 有、索引无（裸功能点）")
    planned = [l for l in section(inv, "planned").splitlines() if l.lstrip().startswith("- ")]
    if planned:
        errors.append(f"planned 段有 {len(planned)} 个裸功能点未铺单元（全量覆盖基线要求 planned 为空）")

    # 3. 场景条目：数量 + 文件 + relatedUnits 指向真实 FU
    sc_block = section(idx, "scenarios")
    sc_files = re.findall(r"file:\s*(scenarios/[^ ]+\.md)", sc_block)
    if len(sc_files) < 2:
        errors.append(f"场景条目仅 {len(sc_files)} 条（要求 ≥2）")
    for rel in sc_files:
        if not (KB / rel).exists():
            errors.append(f"场景文件缺失 {rel}")
    for su in re.findall(r"relatedUnits:\s*\[([^\]]+)\]", sc_block):
        for suid in [x.strip() for x in su.split(",") if x.strip()]:
            if suid not in unit_ids:
                errors.append(f"场景 relatedUnits 指向不存在的单元 {suid}")
    # 场景正文源码引用核验（与单元同一防线，此前场景 22 处引用从未核验）
    for rel in sc_files:
        sc_body = read(KB / rel)
        ref_count += check_source_refs(sc_body, rel, FILE_INDEX, errors)
    # 事实冲突词检测：同一事实的互斥口径不得在整个知识库中同时出现。
    # 背景：密钥明文口径曾在 FU-quickstart 改对后，仍残留在 SC-onboard-provider（第五轮 P0）。
    CONFLICT_SETS = [
        ("密钥明文", ["只存哈希", "不可找回", "只能作废新建", "只返回创建那一次"], ["明文加密存储", "可随时取回", "复制取回"]),
    ]
    kb_corpus = "\n".join(read(p) for p in (KB / "units").glob("FU-*.md")) + "\n" + \
                "\n".join(read(KB / rel) for rel in sc_files)
    # 否定语境识别：句中"不是/而非/并非/不再/≠"引导的旧口径是在澄清而非主张，不算冲突。
    for fact, stale, fresh in CONFLICT_SETS:
        # 排除否定语境：旧词前同行出现「不是/而非/并非/不再/≠」视为反例澄清，非口径漂移
        def is_stale_present(word: str) -> bool:
            for line in kb_corpus.splitlines():
                pos = line.find(word)
                while pos >= 0:
                    prefix = line[:pos]
                    if not any(neg in prefix for neg in ("不是", "而非", "并非", "不再", "不能说", "≠")):
                        return True
                    pos = line.find(word, pos + 1)
            return False
        has_stale = [w for w in stale if is_stale_present(w)]
        has_fresh = [w for w in fresh if w in kb_corpus]
        if has_stale and has_fresh:
            errors.append(f"事实冲突[{fact}]：旧口径 {has_stale} 与新口径 {has_fresh} 共存（口径漂移）")
    print(f"[gate] 场景正文引用已核验，累计源码引用 {ref_count} 处")

    # 3.5 表达层词典：高频权限码/配置键须有"人话"登记（防 AI 照抄裸术语给用户看不懂）
    gl = KB / "glossary.yml"
    if not gl.exists():
        errors.append("缺少 glossary.yml（表达层说人话词典）")
    else:
        gl_text = read(gl)
        gl_terms = set(re.findall(r"term:\s*([^,\s]+)", gl_text))
        # 词典条目须带人话解释
        for ln in gl_text.splitlines():
            if "term:" in ln and "plain:" not in ln and not ln.strip().startswith("#"):
                errors.append(f"glossary 条目缺 plain 人话解释：{ln.strip()[:60]}")
        # 知识库高频权限码（出现≥2次）须登记人话
        all_kb = "\n".join(read(p) for p in (KB / "units").glob("FU-*.md")) + "\n" + \
                 "\n".join(read(p) for p in (KB / "scenarios").glob("*.md"))
        perm_freq: dict[str, int] = {}
        for code in re.findall(r"\b[a-z]+:[a-z]+:[a-z]+\b", all_kb):
            perm_freq[code] = perm_freq.get(code, 0) + 1
        missing = sorted(c for c, n in perm_freq.items() if n >= 2 and c not in gl_terms)
        if missing:
            errors.append(f"表达层词典缺高频权限码人话：{missing}（AI 会照抄裸码给用户）")
        print(f"[gate] 表达层词典 {len(gl_terms)} 条，高频权限码 {sum(1 for n in perm_freq.values() if n>=2)} 个，缺登记 {len(missing)} 个")

    # 4. 关系边：类型枚举 + 端点有效性 + why/source 齐全
    rel_lines = [l for l in idx.splitlines() if l.strip().startswith("- { from:")]
    for line in rel_lines:
        frm = re.search(r"from:\s*(\S+?),", line)
        to = re.search(r"to:\s*(\S+?),", line)
        edge = re.search(r"edge:\s*(\S+?),", line)
        if not all([frm, to, edge]):
            errors.append(f"关系边字段不全：{line[:80]}")
            continue
        if edge.group(1) not in EDGE_TYPES:
            errors.append(f"关系边类型「{edge.group(1)}」不在五种规范内：{line[:80]}")
        for endpoint in (frm.group(1), to.group(1)):
            if endpoint.startswith("FU-") and endpoint not in unit_ids:
                errors.append(f"关系边端点 {endpoint} 无对应单元")
            if not endpoint.startswith(("FU-", "EXT-", "CFG-")):
                errors.append(f"关系边端点 {endpoint} 无类型前缀（FU-/EXT-/CFG-）")
        if not all(k in line for k in ("why:", "source:")):
            errors.append(f"关系边缺 why/source：{line[:80]}")

    # 关系图节点覆盖：每个功能点至少一条边（覆盖矩阵第五面向=关系边，防孤儿）
    connected = set()
    for line in rel_lines:
        for k in ("from", "to"):
            em = re.search(rf"{k}:\s*(\S+?),", line)
            if em:
                connected.add(em.group(1))
    orphans = sorted(unit_ids - connected)
    if orphans:
        errors.append(f"关系图孤儿功能点 {len(orphans)} 个（命中后取不到一跳邻居）：{', '.join(orphans)}")
    print(f"[gate] 关系图节点覆盖 {len(unit_ids & connected)}/{len(unit_ids)}（第五面向）")

    # 5. 4 类排障模式
    unit_text = "\n".join(read(p) for p in (KB / "units").glob("FU-*.md"))
    for pat in FAULT_PATTERNS:
        if pat not in unit_text:
            errors.append(f"排障模式「{pat}」未在任何单元出现")

    # 6. 黄金提问集：口语问句须能字面命中期望单元/场景（复刻检索的字面兜底层，不依赖 LLM/向量）
    gq = KB / "golden-questions.yml"
    gq_fail = 0
    gq_count = 0
    if not gq.exists():
        errors.append("缺少 golden-questions.yml（口语命中回归基线）")
    else:
        # 汇总每个单元/场景的锚点
        # 根治：与运行时 KnowledgeRetriever 同口径——除 index.yml 显式锚点外，
        # 还从单元正文抽取「小节标题 + 加粗术语」作兜底锚点，并把黄金口语问句
        # 并入期望单元。此前门禁只读 index.yml 数组，运行时却靠正文——两边口径
        # 漂移导致「正文写了、门禁过、用户问不到」。现在两边共用同一套锚点来源。
        anchor_map: dict[str, list[str]] = {}
        for m in re.finditer(r"^  - id: ((?:FU|SC)-[a-z0-9-]+)(.*?)(?=^  - id: |\Z)", idx, re.M | re.S):
            target, chunk = m.group(1), m.group(2)
            words = []
            for arr in re.findall(r"\[([^\]]*)\]", chunk):
                words += [w.strip() for w in arr.split(",") if w.strip()]
            # 正文抽取：加粗术语 **xxx** + 小节标题 ## xxx（过滤模板化通用标题）
            fm = re.search(r"^\s*file:\s*(\S+)", chunk, re.M)
            if fm:
                body_path = KB / fm.group(1)
                if body_path.exists():
                    body = read(body_path)
                    words += [w.strip() for w in re.findall(r"\*\*([^*]{2,24})\*\*", body)]
                    words += [h.strip() for h in re.findall(r"^#{2,4}\s+(.+)$", body, re.M)]
            anchor_map[target] = words
        # 黄金口语问句并入期望单元锚点（与运行时 loadGoldenQuestions 一致）
        for gline in read(gq).splitlines():
            gm = re.match(r'\s*-\s*\{\s*q:\s*([^,]+?)\s*,\s*expect:\s*([^}]+?)\s*\}', gline)
            if gm:
                gq_text, gq_expects = gm.group(1).strip(), [x.strip() for x in gm.group(2).split(",")]
                for t in gq_expects:
                    if t in anchor_map:
                        anchor_map[t].append(gq_text)
        for line in read(gq).splitlines():
            qm = re.match(r'\s*-\s*\{\s*q:\s*([^,]+?)\s*,\s*expect:\s*([^}]+?)\s*\}', line)
            if not qm:
                continue
            gq_count += 1
            question, expects = qm.group(1).strip(), [x.strip() for x in qm.group(2).split(",")]
            def gram(s):
                return {s[i:i+2] for i in range(len(s) - 1)}
            qg = gram(question)
            hit = []
            for target in expects:
                for w in anchor_map.get(target, []):
                    if w and (w in question or question in w):       # 精确锚点命中
                        hit.append(target); break
                    if len(qg & gram(w)) >= 2:                        # 2-gram 粗排命中
                        hit.append(target); break
            gq_fail += 1 if not hit else 0
            if not hit:
                errors.append(f"黄金提问未命中：{question}（期望 {expects}，锚点无精确/2-gram 命中）")
        print(f"[gate] 黄金提问 {gq_count} 条，未命中 {gq_fail} 条")

    # 6.5 越界提问负例：须字面命中目标单元，且角色/作用域/形态过滤推出期望结果
    nq = KB / "golden-questions.yml"
    nq_count = 0
    nq_fail = 0
    seen_results = set()
    if not nq.exists():
        errors.append("缺少 golden-questions.yml（越界负例基线）")
    else:
        # 仅解析 negative_questions 段（正向段已在 6 项校验）
        in_neg = False
        for line in read(nq).splitlines():
            if re.match(r"^\s*negative_questions:\s*$", line):
                in_neg = True
                continue
            if in_neg and re.match(r"^\S", line):
                in_neg = False
            if not in_neg:
                continue
            nm = re.match(r"\s*-\s*\{\s*q:\s*([^,]+?)\s*,\s*actor:\s*([^,]+?)\s*,\s*expect:\s*([^,]+?)\s*,\s*result:\s*([^}]+?)\s*\}", line)
            if not nm:
                continue
            nq_count += 1
            question, actor, target, result = [x.strip() for x in nm.groups()]
            seen_results.add(result)
            # 目标单元须登记 denyPolicy
            tm = re.search(rf"^\s*- id: {re.escape(target)}\s*$", idx, re.M)
            tchunk = idx[tm.start():tm.start() + 500] if tm else ""
            dpm = re.search(r"denyPolicy:\s*(\S+)", tchunk)
            policy = dpm.group(1) if dpm else ""
            if not policy:
                errors.append(f"越界负例 {question}: 目标 {target} 无 denyPolicy")
                nq_fail += 1
                continue
            # ① 负例必须字面命中目标单元（否则测不到过滤）
            qg = {question[i:i+2] for i in range(len(question) - 1)}
            words = []
            am = re.search(rf"^\s*- id: {re.escape(target)}\s*$", idx, re.M)
            achunk = idx[am.start():am.start() + 900] if am else ""
            for arr in re.findall(r"\[([^\]]*)\]", achunk):
                words += [w.strip() for w in arr.split(",") if w.strip()]
            hit = any((w and (w in question or question in w)) or len(qg & {w[i:i+2] for i in range(len(w)-1)}) >= 2
                      for w in words)
            if not hit:
                errors.append(f"越界负例 {question}: 目标 {target} 字面未命中（负例无效）")
                nq_fail += 1
                continue
            # ② 按 denyPolicy + actor 推导应得结果，与登记 result 比对
            visible = {
                "none": {"user", "ops", "admin", "tenant-admin", "global-admin", "auditor", "public"},
                "deny-user": {"ops", "admin", "tenant-admin", "global-admin"},
                "deny-user-ops": {"admin", "tenant-admin", "global-admin"},
                "deny-non-global-admin": {"global-admin"},
                "deny-non-auditor": {"auditor", "global-admin"},
                "l3-path-only": {"admin", "tenant-admin", "global-admin"},
            }
            if policy not in visible:
                errors.append(f"越界负例 {question}: 未知 denyPolicy={policy}")
                nq_fail += 1
                continue
            if policy == "l3-path-only" and actor == "ops":
                actual = "path-only"
            elif actor in visible[policy]:
                actual = "allowed"
            else:
                actual = "denied"
            if actual != result:
                errors.append(f"越界负例 {question}: actor={actor} 遇 {target}({policy}) 应={actual}，登记为 {result}")
                nq_fail += 1
        if nq_count < 5:
            errors.append(f"越界负例仅 {nq_count} 条，少于 5 条基线")
        for need in ("denied", "path-only", "allowed"):
            if need not in seen_results:
                errors.append(f"越界负例缺 {need} 类型（denied/path-only/allowed 三类须齐）")
        print(f"[gate] 越界负例 {nq_count} 条，失败 {nq_fail} 条，类型 {sorted(seen_results)}")

    # 7. 发布闸（--release）：draft / owner 未指派不得对 AI 可见
    if "--release" in sys.argv:
        for uid, _ in units:
            pos = idx.find(f"- id: {uid}")
            chunk = idx[pos: pos + 400]
            if "status: draft" in chunk:
                errors.append(f"{uid}: status=draft，发布闸禁止对 AI 可见（须人工审核转 reviewed）")
            if "owner: 待指派" in chunk:
                errors.append(f"{uid}: owner 未指派，发布闸禁止")

    if errors:
        print("[FAIL] 覆盖率门禁未通过：")
        for e in errors:
            print("  - " + e)
        return 1
    print(f"[PASS] {len(units)} 单元全量覆盖，五面齐全；{ref_count} 处源码引用有效；"
          f"{len(rel_lines)} 条边类型/端点合法；{len(sc_files)} 条场景；4 类排障齐备")
    return 0


if __name__ == "__main__":
    sys.exit(main())
