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

    /** 语义召回阈值（方案 §6.3 建议初值，验收期校准）。 */
    private static final double SEMANTIC_THRESHOLD = 0.80d;

    private final Map<String, UnitMeta> units = new LinkedHashMap<>();
    private final Map<String, List<String[]>> relations = new HashMap<>();
    private final Map<String, String> glossary = new LinkedHashMap<>();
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

        // ① 精确锚点 + ② 2-gram 粗排
        final Map<String, Integer> scores = new LinkedHashMap<>();
        for (final UnitMeta u : units.values()) {
            final int score = score(u, q);
            if (score > 0) {
                scores.put(u.id(), score);
            }
        }
        // ③ 语义可选：由调用方在启用 embedding 时注入扩展命中（本层只预留钩子，不引向量库）
        final boolean hit = !scores.isEmpty();

        final List<KnowledgeHit> visible = new ArrayList<>();
        final List<String> filteredIds = new ArrayList<>();
        final List<String> filteredMessages = new ArrayList<>();
        final Set<String> allowedRefs = new HashSet<>();
        final Set<String> involvedTerms = new HashSet<>();

        final List<String> ranked = scores.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey)
                .limit(8)
                .toList();

        for (final String id : ranked) {
            final UnitMeta u = units.get(id);
            final Visibility v = checkVisibility(u, actorRole, globalAdmin, enterprise);
            if (v == Visibility.VISIBLE) {
                visible.add(toHit(u, false));
                allowedRefs.add(u.id());
                collectTerms(u.body(), involvedTerms);
            } else if (v == Visibility.PATH_ONLY) {
                visible.add(toHit(u, true));
                allowedRefs.add(u.id());
            } else {
                filteredIds.add(u.id());
                if (u.denyMessage() != null && !u.denyMessage().isBlank()) {
                    filteredMessages.add(u.denyMessage());
                }
            }
        }

        // 关系边一跳扩展（仅追加可见邻居，不绕过过滤）
        final List<String> expanded = new ArrayList<>();
        for (final String id : ranked) {
            if (!allowedRefs.contains(id)) {
                continue; // 越界主格不得借关系边扩展
            }
            for (final String[] edge : relations.getOrDefault(id, List.of())) {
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

    /** 锚点精确（高分）+ 2-gram 重合（低分）。与门禁脚本字面兜底同口径。 */
    private int score(final UnitMeta u, final String q) {
        int best = 0;
        for (final String alias : u.aliases()) {
            final String a = alias.toLowerCase(Locale.ROOT);
            if (q.contains(a)) {
                best = Math.max(best, 100 + a.length());
            }
        }
        if (best > 0) {
            return best;
        }
        final Set<String> qGrams = grams(q);
        int overlap = 0;
        for (final String anchor : u.allAnchors()) {
            final Set<String> aGrams = grams(anchor.toLowerCase(Locale.ROOT));
            final Set<String> intersection = new HashSet<>(qGrams);
            intersection.retainAll(aGrams);
            overlap = Math.max(overlap, intersection.size());
        }
        // 门禁口径：2-gram 重合对数 ≥2 才计命中
        return overlap >= 2 ? overlap : 0;
    }

    private static Set<String> grams(final String s) {
        final Set<String> out = new HashSet<>();
        for (int i = 0; i < s.length() - 1; i++) {
            out.add(s.substring(i, i + 2));
        }
        return out;
    }

    private KnowledgeHit toHit(final UnitMeta u, final boolean pathOnly) {
        return new KnowledgeHit(u.id(), u.title(), u.menuPath(), u.roles(), u.scope(),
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
        return new UnitMeta(id, title, menuPath, roles, scope, denyPolicy,
                denyMessage, body, aliases, anchorsAll, enterpriseOnly);
    }

    /**
     * 解析场景条目（SC-*）。场景正文是「谁 → 去哪」全角色分叉引导，本身不含越权操作，
     * 故设为全角色可见（public）；但 relatedUnits 若全为企业专属则该场景在 OSS 形态剔除。
     */
    private UnitMeta parseScenario(final Map<?, ?> m) {
        final String id = str(m.get("id"));
        final String file = str(m.get("file"));
        final String title = str(m.get("title"));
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
        return new UnitMeta(id, title, "", List.of("public"), null, "none", "",
                body, aliases, aliases, allEnterprise);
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

    /** 从单元正文的 Markdown 表格抽取某字段的「值」列。 */
    private static String extractField(final String body, final String field) {
        for (final String line : body.split("\\R")) {
            if (line.contains("|") && line.contains(field)) {
                final String[] cells = line.split("\\|");
                if (cells.length >= 3) {
                    return cells[2].trim().replace("**", "");
                }
            }
        }
        return "";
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

    private record UnitMeta(String id, String title, String menuPath, List<String> roles,
                            String scope, String denyPolicy, String denyMessage, String body,
                            List<String> aliases, List<String> allAnchors, boolean enterpriseOnly) {
    }
}
