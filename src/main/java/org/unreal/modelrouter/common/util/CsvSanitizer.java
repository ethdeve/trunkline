package org.unreal.modelrouter.common.util;

/**
 * CSV 单元格净化（OWASP CSV Injection 防护，2026-12 评审）。
 *
 * <p>Excel / WPS / LibreOffice 打开 CSV 时会把以 {@code = + - @}（及制表符 / 回车）
 * <b>开头</b>的单元格按公式求值 —— 攻击者只需让可控文本（实例名、触发原因、
 * 模型名、租户名、traceId……）以 {@code =HYPERLINK(...)} / {@code =cmd|'/c ...'!A1}
 * 开头，就能在打开导出文件的管理员机器上执行公式甚至命令。RFC 4180 的引号转义
 * （逗号 / 引号 / 换行）<b>不</b>防这个：公式注入与分隔符注入是两回事。</p>
 *
 * <p>OWASP 推荐缓解：危险前缀单元格统一加单引号前缀 {@code '}——Excel 将其视为
 * 文本字面量。副作用是极少数以 {@code -} 开头且确实想表达负数的文本列会多一个
 * 引号；数值列（本仓库各导出均为原生 {@code %d} / {@code %f} 写入）不经过本方法，
 * 不受影响。</p>
 *
 * @author Trunkline Team
 */
public final class CsvSanitizer {

    private CsvSanitizer() {
    }

    /**
     * 对 CSV 单元格做公式注入净化：危险前缀加 {@code '} 前缀。
     *
     * <p>只处理前缀，不处理引号 / 分隔符转义 —— 那是各导出器
     * {@code escapeCsv / cell} 的职责（RFC 4180），两者叠加使用。</p>
     *
     * @param value 单元格文本，可为 {@code null}（原样返回 {@code null}）
     * @return 净化后的文本
     */
    public static String sanitize(final String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        final char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@'
                || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }
}
