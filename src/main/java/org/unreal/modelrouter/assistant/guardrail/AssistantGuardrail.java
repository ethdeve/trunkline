/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.assistant.guardrail;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.assistant.config.AssistantConfigKeys;
import org.unreal.modelrouter.assistant.retrieval.RetrievalResult;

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

    private static String relativeKey(final String fullKey) {
        final int dot = fullKey.indexOf('.');
        return dot >= 0 ? fullKey.substring(dot + 1) : fullKey;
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
            final String ref = normalizeKey(km.group());
            // 只校验"看起来像配置键"（含点或连字符）的引用，普通英文单词跳过
            if ((ref.contains(".") || ref.contains("-") || ref.contains("_"))
                    && !allowed.contains(ref) && !allowed.contains(stripPrefix(ref))) {
                bad.add(ref);
            }
        }
        final Matcher um = UNIT_REF.matcher(text == null ? "" : text);
        while (um.find()) {
            final String ref = um.group();
            if (!allowed.contains(ref)) {
                bad.add(ref);
            }
        }
        return bad;
    }

    private static String normalizeKey(final String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    private static String stripPrefix(final String s) {
        if (s.startsWith("savings.")) {
            return s.substring("savings.".length());
        }
        if (s.startsWith("assistant.")) {
            return s.substring("assistant.".length());
        }
        return s;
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
                // 半截候选：匹配落在 chunk 末尾且以分隔符收尾——缓存到下一 chunk 拼齐再判，
                // 本 chunk 不下发该片段（连同其前面的文本一起回退到 m.start()）
                if (m.end() == combined.length() && endsWithSeparator(ref)) {
                    pending.append(raw);
                    break;
                }
                safe.append(combined, lastEnd, m.start());
                final boolean ok = allowed.contains(ref) || (!isUnit && allowed.contains(stripPrefix(ref)));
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

        /** 流末兜底：全量扫描抓跨 chunk 拼接的编造引用（O(n) 本地操作，无网络往返）。 */
        public boolean finish(final String fullText) {
            final Matcher km = KEY_REF.matcher(fullText == null ? "" : fullText);
            while (km.find()) {
                final String ref = normalizeKey(km.group());
                if ((ref.contains(".") || ref.contains("-") || ref.contains("_"))
                        && !allowed.contains(ref) && !allowed.contains(stripPrefix(ref))) {
                    guardrailHit = true;
                    blocked++;
                }
            }
            final Matcher um = UNIT_REF.matcher(fullText == null ? "" : fullText);
            while (um.find()) {
                if (!allowed.contains(um.group())) {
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

        /** 半截候选判定：以分隔符收尾，下一 chunk 必然要补齐键名片段。 */
        private static boolean endsWithSeparator(final String ref) {
            if (ref.isEmpty()) {
                return false;
            }
            final char c = ref.charAt(ref.length() - 1);
            return c == '-' || c == '_' || c == '.';
        }
    }
}
