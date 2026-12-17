/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.guardrail;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;
import org.unreal.modelrouter.savings.config.SavingsConfigKeys;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 输出护栏（方案 §6.1 L3 禁区 + §6.3 输出质量防线）。
 *
 * <p><b>三道保证</b>：① L3 键集合独立硬编码（kill-switch / assistant 9 键 /
 * 计价全族），AI 产物涉及即拒，永不生成写请求；② 引用存在性校验——回答出现的
 * 键名/FU-/SC- ID 必须在本次 allowedRefs 内，否则判幻觉；③ 流式 chunk 增量校验
 * 不打断逐字体验，半截候选跨 chunk 拼接、流末全量兜底。</p>
 *
 * @author Trunkline Team
 */
@Component
public final class AssistantGuardrail {

    // ===== L3 禁区：硬编码键名（含前缀/裸键名两种形态），方案 §6.1 =====
    private static final Set<String> L3_KEYS = buildL3Keys();

    // ===== 合法白名单配置键（prompt 注入的全部键，方案 §6.3 v1.6）=====
    // 这些键由 buildPrompt 注入给模型并要求反引号引用，因此引用校验必须认它们为合法，
    // 否则模型照 prompt 引用的键会被判幻觉剔除，正文被切碎成「答不出来」。
    // 静态键集不随检索结果变化，构件期一次性收录（全限定 / savings./assistant. 前缀 / 裸键名）。
    private static final Set<String> ALLOWED_CONFIG_KEYS = buildAllowedConfigKeys();

    // ===== 引用候选正则：全限定键 / 裸键 / 知识单元 ID =====
    // 键名：savings.xxx / assistant.xxx / 裸键（capability-floor.enabled 等，含 - _ . 片段）
    private static final Pattern KEY_REF = Pattern.compile(
            "(?:savings\\.|assistant\\.)?[a-z][a-z0-9]*(?:[-_][a-z0-9]+)+(?:\\.[a-z][a-z0-9-]*)*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_REF = Pattern.compile("\\b(FU-[a-zA-Z0-9_-]+|SC-[a-zA-Z0-9_-]+)\\b");
    /** 流式 chunk 联合扫描：末尾允许悬空分隔符（[-_.]?）以捕获跨 chunk 的半截候选。 */
    private static final Pattern STREAM_REF = Pattern.compile(
            "\\b(?:savings\\.|assistant\\.)?[a-z][a-z0-9]*(?:[-_.][a-z0-9]+)*[-_.]?"
                    + "|\\b(?:FU|SC)-[a-zA-Z0-9_-]*\\b", Pattern.CASE_INSENSITIVE);

    private static Set<String> buildL3Keys() {
        final Set<String> keys = new LinkedHashSet<>();
        // assistant 自身 9 键（自我提权防线）
        AssistantConfigKeys.ALL.forEach(k -> {
            keys.add(k.fullKey().toLowerCase(Locale.ROOT));
            keys.add(relativeKey(k.fullKey()));
        });
        // kill-switch 三态 + 总闸
        keys.add("governance.kill-switch.feature");
        keys.add("kill-switch.feature");
        keys.add("fallback.price-guard.enabled");
        keys.add("price-guard.enabled");
        // 计价全族（企业形态 URL 前缀 + savings 下计价键；OSS 无价表但仍拒解释性写请求）
        keys.add("provider-price-routing.enabled");
        keys.add("governance.bill.price-table-version");
        keys.add("prices");
        keys.add("pricing");
        keys.add("pricing-advanced");
        keys.add("pricing.enabled");
        // license / edition / 租户隔离 / 密钥 / KMS / 审计
        keys.add("license");
        keys.add("edition");
        keys.add("tenant-isolation");
        keys.add("api-key");
        keys.add("kms");
        keys.add("audit");
        return Set.copyOf(keys);
    }

    /** 收录全部白名单配置键的三种引用形态（均小写存储，与 normalizeKey 对齐）。 */
    private static Set<String> buildAllowedConfigKeys() {
        final Set<String> keys = new LinkedHashSet<>();
        final List<String> allFullKeys = new ArrayList<>();
        SavingsConfigKeys.ALL.forEach(k -> allFullKeys.add(k.fullKey()));
        AssistantConfigKeys.ALL.forEach(k -> allFullKeys.add(k.fullKey()));
        for (final String fullKey : allFullKeys) {
            final String lower = fullKey.toLowerCase(Locale.ROOT);
            keys.add(lower);                                   // trunkline.savings.xxx.yyy
            keys.add(stripTrunklinePrefix(lower));             // savings.xxx.yyy / assistant.xxx
            // 按点分段收录所有后缀子串：KEY_REF 正则只认「首段含 -/_」，对
            // trunkline.savings.governance.budget.threshold-percent 仅截出 threshold-percent，
            // 故须把 threshold-percent、budget.threshold-percent 等各段后缀都登记为合法形态。
            final String[] segments = lower.split("\\.");
            for (int i = 0; i < segments.length; i++) {
                keys.add(String.join(".", java.util.Arrays.copyOfRange(segments, i, segments.length)));
            }
        }
        return Set.copyOf(keys);
    }

    /** 去 trunkline. 一级前缀；非 trunkline. 开头原样返回。 */
    private static String stripTrunklinePrefix(final String lower) {
        return lower.startsWith("trunkline.") ? lower.substring("trunkline.".length()) : lower;
    }

    private static String relativeKey(final String fullKey) {
        final int dot = fullKey.indexOf('.');
        return dot >= 0 ? fullKey.substring(dot + 1) : fullKey;
    }

    /**
     * 统一引用合法性判定：单元 ID 用原始大小写比对 allowedRefs（检索层存的是原始大小写），
     * 配置键用小写比对内置白名单集合。这是修复「合法引用被误删」的核心口径。
     */
    private static boolean isAllowedRef(final String raw, final boolean isUnit, final Set<String> allowedRefs) {
        if (isUnit) {
            // FU-/SC- 单元 ID：检索层 allowedRefs 存原始大小写（SC-first-steps），
            // 不能用小写 raw 去 contains，否则合法 ID 永不匹配。
            return allowedRefs.contains(raw);
        }
        final String lower = normalizeKey(raw);
        return ALLOWED_CONFIG_KEYS.contains(lower)
                || allowedRefs.contains(raw)
                || allowedRefs.contains(lower);
    }

    /** L3 硬拦截：AI 产物（文本/JSON）是否触碰禁区键。命中即拒，永不生成写请求。 */
    public boolean hitsL3(final String aiOutput) {
        if (aiOutput == null || aiOutput.isBlank()) {
            return false;
        }
        final String lower = aiOutput.toLowerCase(Locale.ROOT);
        for (final String k : L3_KEYS) {
            // 词边界避免 "prices" 误伤 "price" 类普通词；键名形态本身含边界
            if (k.length() >= 6 && lower.contains(k)) {
                return true;
            }
        }
        return false;
    }

    public Set<String> l3Keys() {
        return L3_KEYS;
    }

    /** 创建流式校验状态机（chunk 级增量校验）。 */
    public AssistantGuardrail.StreamGuard newStreamGuard(final RetrievalResult retrieval) {
        return new StreamGuard(retrieval);
    }

    /** 单 chunk 校验的便捷方法（内部新建状态机，用于一次性片段）。 */
    public String streamCheck(final String chunk, final RetrievalResult retrieval) {
        return new StreamGuard(retrieval).check(chunk);
    }

    /** 流末全量兜底校验：返回是否命中幻觉。 */
    public boolean streamFinish(final String fullText, final RetrievalResult retrieval) {
        return new StreamGuard(retrieval).finish(fullText);
    }

    /** 非流式全量校验：返回发现的编造引用（allowedRefs 之外的键名/单元 ID）。 */
    public List<String> findHallucinatedRefs(final String text, final RetrievalResult retrieval) {
        final List<String> bad = new ArrayList<>();
        final Set<String> allowed = retrieval.allowedRefs();
        final Matcher km = KEY_REF.matcher(text == null ? "" : text);
        while (km.find()) {
            final String raw = km.group();
            final String ref = normalizeKey(raw);
            // 只校验"看起来像配置键"（含点或连字符）的引用，普通英文单词跳过
            if ((ref.contains(".") || ref.contains("-") || ref.contains("_"))
                    && !isAllowedRef(raw, isUnitRef(raw), allowed)) {
                bad.add(ref);
            }
        }
        final Matcher um = UNIT_REF.matcher(text == null ? "" : text);
        while (um.find()) {
            final String ref = um.group();
            if (!isAllowedRef(ref, true, allowed)) {
                bad.add(ref);
            }
        }
        return bad;
    }

    private static String normalizeKey(final String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /** 是否知识单元 ID 形态（FU-/SC- 前缀，大小写不敏感）。 */
    private static boolean isUnitRef(final String raw) {
        if (raw == null || raw.length() < 3) {
            return false;
        }
        final String lower = raw.toLowerCase(Locale.ROOT);
        return lower.startsWith("fu-") || lower.startsWith("sc-");
    }

    /**
     * 流式 chunk 增量校验状态机（方案 §6.3 ③④）。
     *
     * <p>每个 chunk 下发前扫描引用候选：完成的候选与 allowedRefs 比对——命中下发、
     * 未命中拦截；跨 chunk 的半截候选缓存到下一 chunk 拼齐再判；流末全量兜底。</p>
     */
    public static final class StreamGuard {
        private final Set<String> allowed;
        private final StringBuilder pending = new StringBuilder();
        private int blocked;
        private boolean guardrailHit;

        public StreamGuard(final RetrievalResult retrieval) {
            this.allowed = retrieval.allowedRefs();
        }

        /**
         * 校验一个 chunk，返回可安全下发的文本（编造引用片段已剔除）。
         * 半截候选留到下一 chunk，不在此处下发也不丢弃。
         */
        public String check(final String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return "";
            }
            final String combined = pending.toString() + chunk;
            pending.setLength(0);

            final StringBuilder safe = new StringBuilder();
            int lastEnd = 0;
            final Matcher m = STREAM_REF.matcher(combined);
            while (m.find()) {
                final String raw = m.group();
                final String ref = normalizeKey(raw);
                final boolean isUnit = ref.startsWith("fu-") || ref.startsWith("sc-");
                // 裸英文词（无分隔符）不是引用候选，原样下发
                if (!isUnit && !ref.contains(".") && !ref.contains("-") && !ref.contains("_")) {
                    safe.append(combined, lastEnd, m.end());
                    lastEnd = m.end();
                    continue;
                }
                // 半截候选缓存：只要引用候选落在 chunk 末尾，本 chunk 就不下发、留到下一
                // chunk 拼齐再判。LLM 流式常把引用拆成多段且中间段不以分隔符结尾
                // （SC- | first | -steps、trunkline.savings.governance.budget. | threshold-percent），
                // 若在此就判幻觉删除，会吞字残留成「-steps）。」「trunkline.cent=80」这类残片。
                // 因此不再要求 endsWithSeparator——末尾的 unit 与配置键候选一律缓存。
                // 不会泄漏编造引用：下一 chunk 拼上标点/空格后 m.end()<len 会正常判定；
                // 若到流末仍未拼齐，finish() 全量兜底会拦截。
                if (m.end() == combined.length()) {
                    pending.append(raw);
                    break;
                }
                safe.append(combined, lastEnd, m.start());
                final boolean ok = isAllowedRef(raw, isUnit, allowed);
                if (ok) {
                    safe.append(raw);
                } else {
                    blocked++;
                    guardrailHit = true;
                }
                lastEnd = m.end();
            }
            // 尾部 pending 已缓存的部分不能再下发（它在最后一个匹配里，lastEnd 仍指向它之前）
            if (pending.length() > 0 && combined.endsWith(pending.toString())) {
                if (lastEnd < combined.length() - pending.length()) {
                    safe.append(combined, lastEnd, combined.length() - pending.length());
                }
            } else if (lastEnd < combined.length()) {
                safe.append(combined, lastEnd, combined.length());
            }
            return safe.toString();
        }

        /**
         * 流末冲刷：最后一个 chunk 若为引用候选会被缓存在 pending 等下一 chunk 拼齐，
         * 但流已结束不会再有下一 chunk——此处对 pending 做终局判定，合法则原样下发、
         * 非法则丢弃。返回可补发的文本（可能为空）。须在 {@link #finish(String)} 之前调用。
         */
        public String flush() {
            if (pending.length() == 0) {
                return "";
            }
            final String raw = pending.toString();
            pending.setLength(0);
            final boolean isUnit = isUnitRef(raw);
            return isAllowedRef(raw, isUnit, allowed) ? raw : "";
        }

        /** 流末兜底：全量扫描抓跨 chunk 拼接的编造引用（O(n) 本地操作，无网络往返）。 */
        public boolean finish(final String fullText) {
            final Matcher km = KEY_REF.matcher(fullText == null ? "" : fullText);
            while (km.find()) {
                final String raw = km.group();
                final String ref = normalizeKey(raw);
                if ((ref.contains(".") || ref.contains("-") || ref.contains("_"))
                        && !isAllowedRef(raw, isUnitRef(raw), allowed)) {
                    guardrailHit = true;
                    blocked++;
                }
            }
            final Matcher um = UNIT_REF.matcher(fullText == null ? "" : fullText);
            while (um.find()) {
                if (!isAllowedRef(um.group(), true, allowed)) {
                    guardrailHit = true;
                    blocked++;
                }
            }
            pending.setLength(0);
            return guardrailHit;
        }

        public boolean isGuardrailHit() {
            return guardrailHit;
        }

        public int blockedCount() {
            return blocked;
        }
    }
}
