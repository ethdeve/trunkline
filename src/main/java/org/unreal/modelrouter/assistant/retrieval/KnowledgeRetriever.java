/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.retrieval;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * T-K 知识库运行时检索器（方案 §5 / §6.3）。
 *
 * <p>启动时一次性加载 classpath {@code knowledge/} 的索引、单元正文、场景、词典与关系边，
 * 内存构建索引；每次问答按三层漏斗召回（① 锚点精确 ② 2-gram 粗排 ③ 语义可选），
 * 召回后<b>组装 prompt 前</b>按提问者角色/作用域/形态过滤（读越界第二道墙），
 * 再沿关系边取一跳邻居，产出 {@link RetrievalResult}。</p>
 *
 * <p><b>L3 路径解释豁免</b>：{@code denyPolicy=l3-path-only} 的单元对 OPS 不整条剔除，
 * 而是降级为只含 menuPath/前置条件/形态说明的 pathOnlyView（§6.3 角色可见性过滤例外）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public final class KnowledgeRetriever {

    private static final String KB = "knowledge/";
    private static final String INDEX = KB + "index.yml";
    private static final String GLOSSARY = KB + "glossary.yml";
    private static final String GOLDEN = KB + "golden-questions.yml";
    private static final String SYNONYMS = KB + "synonyms.yml";

    /**
     * 配置键形 token（如 {@code trunkline.savings.governance.kill-switch.feature}）。
     * 「改它会怎样」类问句内嵌完整键串，其 2-gram 是大量泛化英文对（sa/av/vi/in…），
     * 会与几十个单元的锚点重合，一次问出 8-10 个命中单元 → Prompt 膨胀 → 生成超时。
     * 故键串只参与精确 alias 匹配（键路径已登记为别名），不参与 2-gram 粗排。
     *
     * <p>实现为单遍字符扫描（不引入正则：嵌套量词易触发 SpotBugs ReDOS 告警）。
     * 判据：token 含 {@code '.'} 且全部字符属于 {@code [a-z0-9-.*{}]}。</p>
     */
    private static String stripConfigKeyTokens(final String q) {
        final StringBuilder out = new StringBuilder(q.length());
        int start = -1;
        boolean dotted = false;
        for (int i = 0; i <= q.length(); i++) {
            final boolean inToken = i < q.length() && isKeyChar(q.charAt(i));
            if (inToken) {
                if (start < 0) {
                    start = i;
                    dotted = false;
                }
                if (q.charAt(i) == '.') {
                    dotted = true;
                }
            } else if (start >= 0) {
                // 非键字符或结尾：键形 token 整体替换为空格，其余原样保留
                if (dotted) {
                    out.append(' ');
                } else {
                    out.append(q, start, i);
                }
                if (i < q.length()) {
                    out.append(q.charAt(i));
                }
                start = -1;
            } else if (i < q.length()) {
                // 非键形字符原样保留。缺此分支会让纯中文问句被剥成空串，
                // 2-gram 粗排形同虚设（现场召回率低的真正根因）。
                out.append(q.charAt(i));
            }
        }
        return out.toString();
    }

    private static boolean isKeyChar(final char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '*' || c == '{' || c == '}';
    }

    /** 企业专属单元在 OSS 形态下的兜底文案：区别于「角色不符」，避免答非所问。 */
    private static final String ENTERPRISE_ONLY_MESSAGE =
            "这是企业版专属功能，当前 OSS 形态不可用，需企业版 license。";

    /** 关系边一跳扩展的全局上限：防止小命中集借邻居把 Prompt 再次撑大。 */
    private static final int MAX_EXPANDED = 2;

    /** 单次召回进入 Prompt 的知识单元上限（每个单元正文数千字符，上限直接约束首字延迟）。 */
    private static final int MAX_VISIBLE_HITS = 5;

    /**
     * 正文自动锚点的权重档位（低于显式锚点的 {@code 100+len}、高于 2-gram 重合对数），
     * 保证「index.yml 显式登记」始终优先，正文里抽出的术语只作兜底召回。
     */
    private static final int AUTO_ANCHOR_BASE = 50;

    /** 语义召回阈值（方案 §6.3 建议初值，验收期校准）。 */
    private static final double SEMANTIC_THRESHOLD = 0.80d;

    private final Map<String, UnitMeta> units = new LinkedHashMap<>();
    private final Map<String, List<String[]>> relations = new HashMap<>();
    private final Map<String, String> glossary = new LinkedHashMap<>();
    /** P0 问句归一化：口语词 → 规范词（最长匹配优先），仅用于字面打分，不改写用户原问题。 */
    private final Map<String, String> synonyms = new LinkedHashMap<>();
    private final List<String> synonymKeys = new ArrayList<>();
    /** 规范词自身集合：扫描时优先命中，防止「查看」里的「看」被二次替换成「查看看」。 */
    private final List<String> canonicalKeys = new ArrayList<>();
    /**
     * 正文自动锚点（Markdown 标题 / 加粗术语 / 一句话结论）与黄金口语问句，按单元 ID 归集。
     * 与 UnitMeta 的显式 anchor 分开存放：显式锚点恒定高分优先，这些只作兜底召回，
     * 避免正文里任意词汇污染精确匹配档位。
     */
    private final Map<String, List<String>> autoAnchors = new HashMap<>();
    private volatile boolean loaded = false;

    @PostConstruct
    public void load() {
        try {
            final Map<String, Object> idx = loadYaml(INDEX);
            final Object unitsObj = idx.get("units");
            if (unitsObj instanceof List<?> list) {
                for (final Object o : list) {
                    if (o instanceof Map<?, ?> m) {
                        final UnitMeta meta = parseUnit(m);
                        units.put(meta.id(), meta);
                    }
                }
            }
            final Object scenariosObj = idx.get("scenarios");
            if (scenariosObj instanceof List<?> list) {
                for (final Object o : list) {
                    if (o instanceof Map<?, ?> m) {
                        final UnitMeta meta = parseScenario(m);
                        units.put(meta.id(), meta);
                    }
                }
            }
            final Object relObj = idx.get("relations");
            if (relObj instanceof List<?> list) {
                for (final Object o : list) {
                    if (o instanceof Map<?, ?> m) {
                        final String from = str(m.get("from"));
                        final String to = str(m.get("to"));
                        if (from == null || to == null) {
                            continue;
                        }
                        final Object edgeObj = m.get("edge");
                        final String edge = edgeObj == null ? "关联" : String.valueOf(edgeObj);
                        relations.computeIfAbsent(from, k -> new ArrayList<>()).add(new String[]{edge, to});
                    }
                }
            }
            loadGlossary();
            loadSynonyms();
            // T-K 根治：把黄金提问的口语问句并入对应单元/场景的运行时锚点。
            // 此前 golden-questions.yml 只被门禁脚本消费，运行时检索器不加载，
            // 导致「库里有、门禁过、用户仍问不到」。这里在索引构建期注入，
            // 与显式 anchor 同档召回（口语问句即最高价值的 alias）。
            loadGoldenQuestions();
            loaded = true;
            log.info("知识检索器加载完成：{} 单元 / {} 关系边起点 / {} 术语",
                    units.size(), relations.size(), glossary.size());
        } catch (final Exception e) {
            log.error("知识库加载失败，AI 问答将走未覆盖兜底", e);
        }
    }

    /**
     * 执行一次检索。
     *
     * @param question      用户口语问句
     * @param actorRole     提问者逻辑角色码：user / ops / admin / auditor / public
     * @param globalAdmin   是否平台超管作用域
     * @param enterprise    是否企业形态（false=OSS，企业专属单元被形态过滤）
     * @return 检索结果
     */
    public RetrievalResult retrieve(final String question, final String actorRole,
                                    final boolean globalAdmin, final boolean enterprise) {
        if (!loaded || question == null || question.isBlank()) {
            return RetrievalResult.empty();
        }
        final String q = question.toLowerCase(Locale.ROOT).trim();
        // 键串只走 alias 精确匹配；2-gram 粗排用剥掉键串后的文本，防泛化 bigram 引爆多命中
        final String qRawForGrams = stripConfigKeyTokens(q);
        // P0 止血：原句与归一化句都打分取高——原句保精度，归一化句补同义召回。
        // 归一化只作用于字面打分，用户原问题仍原样进 Prompt。
        final String qNorm = normalizeForMatch(q);
        final String qNormForGrams = normalizeForMatch(qRawForGrams);

        final Map<String, Integer> scores = new LinkedHashMap<>();
        for (final UnitMeta u : units.values()) {
            final int raw = score(u, q, qRawForGrams);
            final int norm = raw > 0 && qNorm.equals(q) ? raw : score(u, qNorm, qNormForGrams);
            final int best = Math.max(raw, norm);
            if (best > 0) {
                scores.put(u.id(), best);
            }
        }
        // ③ 语义可选：由调用方在启用 embedding 时注入扩展命中（本层只预留钩子，不引向量库）
        final List<String> ranked = scores.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey)
                .limit(MAX_VISIBLE_HITS)
                .toList();
        return assemble(ranked, actorRole, globalAdmin, enterprise, !scores.isEmpty());
    }

    /**
     * P1 意图路由专用：按 LLM 选出的单元 ID 直接组装检索结果，复用完全相同的角色/形态过滤。
     * 未登记 ID 静默忽略；无有效 ID 返回空结果，绝不把越界正文带进 Prompt。
     * allowedRefs 仍由本方法产出，Guardrail 的引用校验口径不变。
     */
    public RetrievalResult retrieveByIds(final List<String> ids, final String actorRole,
                                         final boolean globalAdmin, final boolean enterprise) {
        if (ids == null || ids.isEmpty()) {
            return RetrievalResult.empty();
        }
        final List<String> valid = ids.stream()
                .filter(units::containsKey)
                .limit(MAX_VISIBLE_HITS)
                .toList();
        return assemble(valid, actorRole, globalAdmin, enterprise, !valid.isEmpty());
    }

    /**
     * LLM 意图路由的候选清单：只给当前角色/形态可见的单元，从源头杜绝越界引用。
     * 条目带标题与菜单路径，LLM 仅做「问句 → 单元 ID」的受限分类，不生成内容。
     */
    public List<CatalogEntry> catalog(final String actorRole, final boolean globalAdmin,
                                      final boolean enterprise) {
        final List<CatalogEntry> out = new ArrayList<>();
        for (final UnitMeta u : units.values()) {
            if (checkVisibility(u, actorRole, globalAdmin, enterprise) == Visibility.VISIBLE) {
                out.add(new CatalogEntry(u.id(), u.title(), u.menuPath()));
            }
        }
        return List.copyOf(out);
    }

    /**
     * 未命中兜底：按问句字符与单元标题/菜单/锚点的重合度，推荐最相关的可见功能。
     * 让「换个说法」变成「你是不是想问 X（菜单路径）」，用户总能落地到具体页面。
     */
    public List<CatalogEntry> suggest(final String question, final String actorRole,
                                      final boolean globalAdmin, final boolean enterprise) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        final Set<Character> qChars = new HashSet<>();
        for (int i = 0; i < question.length(); i++) {
            final char c = question.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                qChars.add(Character.toLowerCase(c));
            }
        }
        final List<Map.Entry<CatalogEntry, Integer>> scored = new ArrayList<>();
        for (final CatalogEntry e : catalog(actorRole, globalAdmin, enterprise)) {
            final UnitMeta u = units.get(e.id());
            final String text = (e.title() + " " + e.menuPath() + " "
                    + String.join(" ", u == null ? List.of() : u.allAnchors()))
                    .toLowerCase(Locale.ROOT);
            int overlap = 0;
            for (final char c : qChars) {
                if (text.indexOf(c) >= 0) {
                    overlap++;
                }
            }
            if (overlap > 0) {
                scored.add(Map.entry(e, overlap));
            }
        }
        return scored.stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(5)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** 从 ranked ID 列表组装完整检索结果；retrieve 与 retrieveByIds 共用，过滤口径唯一。 */
    private RetrievalResult assemble(final List<String> ranked, final String actorRole,
                                     final boolean globalAdmin, final boolean enterprise,
                                     final boolean hit) {
        final List<KnowledgeHit> visible = new ArrayList<>();
        final List<String> filteredIds = new ArrayList<>();
        final List<String> filteredMessages = new ArrayList<>();
        final Set<String> allowedRefs = new HashSet<>();
        final Set<String> involvedTerms = new HashSet<>();

        // 主格优先：最高分命中若被形态/角色过滤，低分可见单元不进 prompt。
        // 否则 LLM 会拿旁支知识含糊掉用户真正问的越界功能（现场缺陷：「租户怎么添加」答「不确定」），
        // 反过来也不能让旁支越界盖掉正确回答（「日志在哪看」须正常答审计合规）。
        final boolean topFiltered = !ranked.isEmpty()
                && checkVisibility(units.get(ranked.get(0)), actorRole, globalAdmin, enterprise) == Visibility.FILTERED;

        for (final String id : ranked) {
            final UnitMeta u = units.get(id);
            final Visibility v = checkVisibility(u, actorRole, globalAdmin, enterprise);
            if (v == Visibility.VISIBLE) {
                if (topFiltered) {
                    continue;
                }
                visible.add(toHit(u, false));
                allowedRefs.add(u.id());
                collectTerms(u.body(), involvedTerms);
            } else if (v == Visibility.PATH_ONLY) {
                visible.add(toHit(u, true));
                allowedRefs.add(u.id());
            } else {
                filteredIds.add(u.id());
                // 形态过滤优先于角色过滤：OSS 下问企业专属功能，应说「企业版专属」，
                // 不能拿「角色不符」兜底糊弄（现场缺陷：admin 问「多租户怎么建」答非所问）。
                if (u.enterpriseOnly() && !enterprise) {
                    filteredMessages.add(ENTERPRISE_ONLY_MESSAGE);
                } else if (u.denyMessage() != null && !u.denyMessage().isBlank()) {
                    filteredMessages.add(u.denyMessage());
                }
            }
        }

        // 关系边一跳扩展（仅追加可见邻居，不绕过过滤；全局限 MAX_EXPANDED 个防 Prompt 膨胀）
        final List<String> expanded = new ArrayList<>();
        for (final String id : topFiltered ? List.<String>of() : ranked) {
            if (!allowedRefs.contains(id) || expanded.size() >= MAX_EXPANDED) {
                continue; // 越界主格不得借关系边扩展；扩展配额用满即止
            }
            for (final String[] edge : relations.getOrDefault(id, List.of())) {
                if (expanded.size() >= MAX_EXPANDED) {
                    break;
                }
                final String neighborId = edge[1];
                final UnitMeta neighbor = units.get(neighborId);
                if (neighbor == null || allowedRefs.contains(neighborId)) {
                    continue;
                }
                if (checkVisibility(neighbor, actorRole, globalAdmin, enterprise) == Visibility.VISIBLE) {
                    visible.add(toHit(neighbor, false));
                    allowedRefs.add(neighborId);
                    collectTerms(neighbor.body(), involvedTerms);
                    expanded.add(neighborId);
                }
            }
        }

        final List<String> terms = involvedTerms.stream()
                .filter(glossary::containsKey)
                .map(t -> t + "：" + glossary.get(t))
                .limit(12)
                .toList();

        return new RetrievalResult(visible, filteredIds, filteredMessages, allowedRefs,
                expanded, terms, hit);
    }

    /** 仅供测试/诊断：索引里的单元 ID 全集。 */
    public Set<String> unitIds() {
        return Set.copyOf(units.keySet());
    }

    // ========== 内部 ==========

    private enum Visibility { VISIBLE, PATH_ONLY, FILTERED }

    private Visibility checkVisibility(final UnitMeta u, final String actorRole,
                                       final boolean globalAdmin, final boolean enterprise) {
        final String role = actorRole == null ? "public" : actorRole.toLowerCase(Locale.ROOT);
        final boolean isPublic = u.roles().contains("public");
        final boolean globalScope = "globalAdmin".equals(u.scope());

        // 形态：企业专属单元在 OSS 形态下整条剔除
        if (u.enterpriseOnly() && !enterprise) {
            return Visibility.FILTERED;
        }
        // 作用域：平台超管单元，租户级 admin/ops 亦不可见
        if (globalScope && !globalAdmin) {
            return Visibility.FILTERED;
        }
        // 角色：public 全员可见；否则须在 roles 内
        if (!isPublic && !u.roles().contains(role)) {
            // L3 路径解释豁免：OPS 命中 l3-path-only 单元时降级为路径模式
            if ("l3-path-only".equals(u.denyPolicy()) && "ops".equals(role)) {
                return Visibility.PATH_ONLY;
            }
            return Visibility.FILTERED;
        }
        return Visibility.VISIBLE;
    }

    /** 显式锚点精确（高分）+ 正文自动锚点/黄金问句精确（中分）+ 2-gram 重合（低分）。与门禁脚本字面兜底同口径。 */
    private int score(final UnitMeta u, final String q, final String qForGrams) {
        int best = 0;
        // ① 显式锚点（aliases/symptoms/english/asks/title）：最高档，保持既有优先级。
        //    锚点与问句必须走「同一」归一化，否则「开租户」与「租户怎么添加」仍对不上。
        for (final String alias : u.aliases()) {
            final String a = normalizeForMatch(alias.toLowerCase(Locale.ROOT));
            if (q.contains(a)) {
                best = Math.max(best, 100 + a.length());
            }
        }
        if (best > 0) {
            return best;
        }
        // ② 正文自动锚点 + 黄金口语问句：中档兜底，解决「库里有正文、锚点没登记」的漏召回
        for (final String auto : autoAnchors.getOrDefault(u.id(), List.of())) {
            final String a = normalizeForMatch(auto.toLowerCase(Locale.ROOT));
            if (a.length() >= 2 && q.contains(a)) {
                best = Math.max(best, AUTO_ANCHOR_BASE + a.length());
            }
        }
        if (best > 0) {
            return best;
        }
        // ③ 2-gram 粗排：显式锚点 + 自动锚点都参与，重合对数 ≥2 才计命中；
        //    问句侧用剥掉配置键串的文本（CONFIG_KEY_TOKEN 注释说明为何）
        final Set<String> qGrams = grams(qForGrams);
        final List<String> allAnchors = new ArrayList<>(u.allAnchors());
        allAnchors.addAll(autoAnchors.getOrDefault(u.id(), List.of()));
        double bestRatio = 0;
        for (final String anchor : allAnchors) {
            final Set<String> aGrams = grams(normalizeForMatch(anchor.toLowerCase(Locale.ROOT)));
            if (aGrams.isEmpty()) {
                continue;
            }
            final Set<String> intersection = new HashSet<>(qGrams);
            intersection.retainAll(aGrams);
            if (intersection.size() < 2) {
                continue;
            }
            // 短锚点完全命中优先于长锚点蹭到通用 gram（「怎么」「添加」）。
            // 绝对重合数会让长锚点垄断 Top5，把真正目标挤出去。
            final double ratio = (double) intersection.size() / Math.min(qGrams.size(), aGrams.size());
            bestRatio = Math.max(bestRatio, ratio);
        }
        // 2-gram 档固定落在 10~40，低于正文自动锚点 50、显式锚点 100+，保持原有优先级
        return bestRatio > 0 ? (int) (10 + bestRatio * 30) : 0;
    }

    private static Set<String> grams(final String s) {
        final Set<String> out = new HashSet<>();
        for (int i = 0; i < s.length() - 1; i++) {
            out.add(s.substring(i, i + 2));
        }
        return out;
    }

    private KnowledgeHit toHit(final UnitMeta u, final boolean pathOnly) {
        return new KnowledgeHit(u.id(), u.title(), u.summary(), u.menuPath(), u.roles(), u.scope(),
                u.denyPolicy(), u.denyMessage(), u.body(), 0, pathOnly);
    }

    private void collectTerms(final String body, final Set<String> out) {
        for (final String term : glossary.keySet()) {
            if (body.contains(term)) {
                out.add(term);
            }
        }
    }

    private UnitMeta parseUnit(final Map<?, ?> m) {
        final String id = str(m.get("id"));
        final String file = str(m.get("file"));
        final List<String> roles = strList(m.get("roles"));
        final String scope = str(m.get("scope"));
        final String denyPolicy = str(m.get("denyPolicy"));
        final String title = str(m.get("title"));
        final String summary = str(m.get("summary"));
        final String menuPath = str(m.get("menuPath"));

        final List<String> aliases = new ArrayList<>();
        final List<String> anchorsAll = new ArrayList<>();
        final Object anchorsObj = m.get("anchors");
        if (anchorsObj instanceof Map<?, ?> am) {
            for (final Object key : List.of("aliases", "symptoms", "english", "asks")) {
                final List<String> vals = strList(am.get(key));
                aliases.addAll(vals);
                anchorsAll.addAll(vals);
            }
        }
        if (title != null) {
            anchorsAll.add(title);
        }

        final String body = readResource(KB + file);
        final String denyMessage = extractField(body, "角色不符口径");
        // index.yml 无 enterpriseOnly 字段：从单元「适用版本=企业版」判定形态（OSS 命中即过滤）。
        final boolean enterpriseOnly = extractField(body, "适用版本").contains("企业版");
        // T-K 根治：从正文抽取标题/加粗术语/一句话结论作为兜底锚点（不依赖人工在 index.yml 补 alias）。
        autoAnchors.computeIfAbsent(id, k -> new ArrayList<>()).addAll(extractBodyAnchors(body));
        // 「角色不符口径」行已被 extractField 抽成 denyMessage 单独用于越权兜底，
        // 若留在正文里会被 LLM 当成答案照抄（现场缺陷：平台超管问「多租户怎么建」，
        // AI 原样念出「提问者不是平台超管时…回答：…」整条规则）。此处剥离，只喂知识正文。
        return new UnitMeta(id, title, summary, menuPath, roles, scope, denyPolicy,
                denyMessage, stripRoleRuleLines(body), aliases, anchorsAll, enterpriseOnly);
    }

    /**
     * 解析场景条目（SC-*）。场景正文是「谁 → 去哪」全角色分叉引导，本身不含越权操作，
     * 故设为全角色可见（public）；但 relatedUnits 若全为企业专属则该场景在 OSS 形态剔除。
     */
    private UnitMeta parseScenario(final Map<?, ?> m) {
        final String id = str(m.get("id"));
        final String file = str(m.get("file"));
        final String title = str(m.get("title"));
        final String summary = str(m.get("summary"));
        final String body = readResource(KB + file);

        final List<String> aliases = new ArrayList<>();
        final Object anchorsObj = m.get("anchors");
        if (anchorsObj instanceof Map<?, ?> am) {
            aliases.addAll(strList(am.get("asks")));
        }
        if (title != null) {
            aliases.add(title);
        }

        // 场景整条返回：仅当所有 relatedUnits 都是企业专属时才按形态过滤。
        final List<String> related = strList(m.get("relatedUnits"));
        final boolean allEnterprise = !related.isEmpty() && related.stream().allMatch(uid -> {
            final UnitMeta u = units.get(uid);
            return u != null && u.enterpriseOnly();
        });
        autoAnchors.computeIfAbsent(id, k -> new ArrayList<>()).addAll(extractBodyAnchors(body));
        return new UnitMeta(id, title, summary, "", List.of("public"), null, "none", "",
                stripRoleRuleLines(body), aliases, aliases, allEnterprise);
    }

    /**
     * T-K 根治：从知识单元正文抽取「兜底锚点」——Markdown 小节标题、加粗术语、
     * 一句话结论里的功能名。这样正文写了但 index.yml 忘记登记 alias 的功能
     * （如「供应商模板」）也能被问到，无需「差一个补一个」地手工维护锚点。
     *
     * <p>过滤掉模板化的通用小标题（元数据头/怎么进/锚点等）与过短/过长的词，
     * 避免泛化词污染召回；这些锚点只进中档（{@link #AUTO_ANCHOR_BASE}），
     * 不覆盖显式锚点的最高档。</p>
     */
    private static List<String> extractBodyAnchors(final String body) {
        final Set<String> out = new LinkedHashSet<>();
        if (body == null || body.isBlank()) {
            return List.of();
        }
        final Set<String> boilerplate = Set.of("元数据头", "是什么 / 给谁用", "是什么/给谁用",
                "怎么进", "怎么用 / 怎么配", "怎么用/怎么配", "出问题怎么办", "锚点",
                "起草与审核留痕", "面向覆盖", "一句话结论（第一句即答）", "一句话结论",
                "正式名", "别名/口语", "症状词", "英文");
        for (final String line : body.split("\\R")) {
            final String t = line.trim();
            // ① Markdown 小节标题：## xxx / ### xxx（去掉行尾的 （FU-xxx） 来源标注）
            if (t.startsWith("#")) {
                addAnchorCandidate(out, stripTrailingParen(t.replaceFirst("^#+\\s*", "")), boilerplate);
            }
            // ② 加粗术语：**xxx**，可能是行内多个（一句话结论里尤其密集）
            final java.util.regex.Matcher bm = java.util.regex.Pattern.compile("\\*\\*([^*]+)\\*\\*").matcher(t);
            while (bm.find()) {
                addAnchorCandidate(out, stripTrailingParen(bm.group(1).trim()), boilerplate);
            }
        }
        return new ArrayList<>(out);
    }

    /** 收一个锚点候选：长度 2~24、含中文或字母、非模板化小标题才收。 */
    private static void addAnchorCandidate(final Set<String> out, final String raw,
                                           final Set<String> boilerplate) {
        if (raw == null) {
            return;
        }
        final String s = raw.trim();
        if (s.length() < 2 || s.length() > 24 || boilerplate.contains(s)) {
            return;
        }
        // 去掉纯符号/纯数字/表格残留；至少含一个中文或字母
        boolean meaningful = false;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (Character.isLetter(c)) {
                meaningful = true;
                break;
            }
        }
        if (meaningful) {
            out.add(s);
        }
    }

    /** 去掉行尾的 （xxx） / (xxx) 来源标注，如「一句话结论（第一句即答）」。 */
    private static String stripTrailingParen(final String s) {
        return s.replaceFirst("[（(][^）)]*[）)]\\s*$", "").trim();
    }

    /**
     * T-K 根治：加载 golden-questions.yml 的 {@code questions[].q}，把真实口语问句
     * 作为期望单元/场景的运行时锚点注入。此前该文件仅供门禁脚本 ${@code check_knowledge_coverage.py}
     * 校验，运行时检索器不读取——于是「门禁通过、用户照样问不到」。现在索引构建期并入，
     * 口语问句作中档兜底锚点参与召回（与正文抽取同档，不覆盖显式 alias 的最高档）。
     */
    private void loadGoldenQuestions() {
        try {
            final Map<String, Object> g = loadYaml(GOLDEN);
            final Object qs = g.get("questions");
            if (!(qs instanceof List<?> list)) {
                return;
            }
            int injected = 0;
            for (final Object o : list) {
                if (!(o instanceof Map<?, ?> m)) {
                    continue;
                }
                final String q = str(m.get("q"));
                if (q == null || q.isBlank()) {
                    continue;
                }
                // expect 既可能是单个 ID，也可能是 ID 列表（门禁口径「命中任一即通过」）
                final List<String> targets = m.get("expect") instanceof Collection<?> c
                        ? c.stream().map(String::valueOf).map(String::trim).toList()
                        : List.of(str(m.get("expect")));
                for (final String expect : targets) {
                    if (expect == null || !units.containsKey(expect)) {
                        continue;
                    }
                    autoAnchors.computeIfAbsent(expect, k -> new ArrayList<>()).add(q.trim());
                    injected++;
                }
            }
            log.debug("黄金口语问句并入运行时锚点：{} 条", injected);
        } catch (final Exception e) {
            log.warn("黄金提问加载失败，运行时仅靠显式锚点+正文抽取: {}", e.toString());
        }
    }

    /** P0：加载问句归一化词典，按词长降序排列保证「开通」先于「开」被替换。 */
    private void loadSynonyms() {
        try {
            final Map<String, Object> y = loadYaml(SYNONYMS);
            final Object groupsObj = y.get("groups");
            if (!(groupsObj instanceof List<?> groups)) {
                return;
            }
            for (final Object o : groups) {
                if (!(o instanceof Map<?, ?> m)) {
                    continue;
                }
                final String canonical = str(m.get("canonical"));
                if (canonical == null || canonical.isBlank()) {
                    continue;
                }
                for (final String w : strList(m.get("words"))) {
                    if (w.isBlank() || w.equals(canonical)) {
                        continue;
                    }
                    synonyms.put(w.toLowerCase(Locale.ROOT), canonical.toLowerCase(Locale.ROOT));
                }
            }
            synonymKeys.addAll(synonyms.keySet());
            synonymKeys.sort((a, b) -> Integer.compare(b.length(), a.length()));
            canonicalKeys.addAll(new LinkedHashSet<>(synonyms.values()));
            canonicalKeys.sort((a, b) -> Integer.compare(b.length(), a.length()));
            log.info("问句同义词加载完成：{} 条，规范词 {} 个", synonyms.size(), canonicalKeys.size());
        } catch (final Exception e) {
            log.warn("同义词词典加载失败，仅用原始问句召回: {}", e.toString());
        }
    }

    /**
     * 单次左→右扫描归一化（包级可见便于单测）：规范词优先整段保留，其余按最长匹配替换。
     * 不能反复 replace——规范词本身含同义词字符（「查看」含「看」）会被二次替换成「查看看」。
     * 只用于字面打分，不改写喂给 LLM 的正文/原问题。
     */
    public String normalizeForMatch(final String s) {
        if (s == null || s.isEmpty() || synonymKeys.isEmpty()) {
            return s;
        }
        final StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            boolean matched = false;
            for (final String c : canonicalKeys) {
                if (s.startsWith(c, i)) {
                    out.append(c);
                    i += c.length();
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                for (final String w : synonymKeys) {
                    if (s.startsWith(w, i)) {
                        out.append(synonyms.get(w));
                        i += w.length();
                        matched = true;
                        break;
                    }
                }
            }
            if (!matched) {
                out.append(s.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    private void loadGlossary() {
        try {
            final Map<String, Object> g = loadYaml(GLOSSARY);
            // glossary.yml 按分组组织（permissions / configKeys / products / internals ...），
            // 每组都是 - {term, plain, source} 列表——遍历全部顶层列表收集。
            for (final Object group : g.values()) {
                if (group instanceof List<?> list) {
                    for (final Object o : list) {
                        if (o instanceof Map<?, ?> m) {
                            final String term = str(m.get("term"));
                            final String plain = str(m.get("plain"));
                            if (term != null && plain != null) {
                                glossary.put(term, plain);
                            }
                        }
                    }
                }
            }
        } catch (final Exception e) {
            log.warn("术语词典加载失败，表达层将无术语解释: {}", e.toString());
        }
    }

    private Map<String, Object> loadYaml(final String path) throws IOException {
        final ClassPathResource res = new ClassPathResource(path);
        try (InputStream in = res.getInputStream()) {
            final Object obj = new Yaml().load(in);
            return obj instanceof Map<?, ?> m ? castMap(m) : new HashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(final Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private static String readResource(final String path) {
        try {
            final ClassPathResource res = new ClassPathResource(path);
            if (!res.exists()) {
                return "";
            }
            return new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            log.warn("知识单元读取失败 {}: {}", path, e.toString());
            return "";
        }
    }

    /**
     * 剥离正文里「角色不符口径」这类元规则行——它已被 {@link #extractField} 抽成 denyMessage
     * 单独用于越权兜底，再留在正文里会被 LLM 当作答案照抄（把条件规则念成回答）。
     * 只按行匹配含该字段标记的行，不碰正常知识正文；空正文原样返回。
     */
    private static String stripRoleRuleLines(final String body) {
        if (body == null || body.isBlank()) {
            return body;
        }
        final StringBuilder out = new StringBuilder(body.length());
        for (final String line : body.split("\\R", -1)) {
            if (line.contains("角色不符口径")) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    /** 从单元正文的 Markdown 表格抽取某字段的「值」列。 */
    private static String extractField(final String body, final String field) {
        for (final String line : body.split("\\R")) {
            if (line.contains("|") && line.contains(field)) {
                final String[] cells = line.split("\\|");
                if (cells.length >= 3) {
                    final String raw = cells[2].trim().replace("**", "");
                    // 「角色不符口径」列写的是完整条件规则句（含「提问者…不得给出…；回答：「…」」），
                    // 越权兜底只应输出「回答：」后的纯答复，否则把内部规则原文暴露给用户（现场缺陷）。
                    if ("角色不符口径".equals(field)) {
                        return extractDenyAnswer(raw);
                    }
                    return raw;
                }
            }
        }
        return "";
    }

    /** 从「…；回答：「给用户的答复」。」中只取引号内答复；无该结构时原样返回。 */
    private static String extractDenyAnswer(final String raw) {
        final int open = raw.indexOf("回答：「");
        if (open < 0) {
            return raw;
        }
        final int from = open + "回答：「".length();
        final int close = raw.indexOf("」", from);
        return close > from ? raw.substring(from, close).trim() : raw;
    }

    private static String str(final Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private static List<String> strList(final Object o) {
        if (o instanceof Collection<?> c) {
            return c.stream().map(String::valueOf).map(String::trim).collect(Collectors.toList());
        }
        return List.of();
    }

    private record UnitMeta(String id, String title, String summary, String menuPath, List<String> roles,
                            String scope, String denyPolicy, String denyMessage, String body,
                            List<String> aliases, List<String> allAnchors, boolean enterpriseOnly) {
    }

    /** 意图路由/兜底推荐用的功能目录条目，只含可安全展示的元信息。 */
    public record CatalogEntry(String id, String title, String menuPath) {
    }
}
