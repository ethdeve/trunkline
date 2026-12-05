package org.unreal.modelrouter.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link CsvSanitizer} 公式注入净化测试（2026-12 评审）。
 *
 * @author Trunkline Team
 */
@DisplayName("CsvSanitizer CSV 公式注入净化测试")
class CsvSanitizerTest {

    @Test
    @DisplayName("危险前缀（= + - @ 制表符 回车）统一加单引号前缀")
    void dangerousPrefixes_shouldBePrefixedWithQuote() {
        assertEquals("'=cmd|'/c calc'!A1", CsvSanitizer.sanitize("=cmd|'/c calc'!A1"));
        assertEquals("'=HYPERLINK(\"http://evil\")", CsvSanitizer.sanitize("=HYPERLINK(\"http://evil\")"));
        assertEquals("'+SUM(A1:A2)", CsvSanitizer.sanitize("+SUM(A1:A2)"));
        assertEquals("'@SUM(A1)", CsvSanitizer.sanitize("@SUM(A1)"));
        assertEquals("'-1;DROP TABLE x", CsvSanitizer.sanitize("-1;DROP TABLE x"));
        assertEquals("'\t=cmd", CsvSanitizer.sanitize("\t=cmd"));
        assertEquals("'\r=cmd", CsvSanitizer.sanitize("\r=cmd"));
    }

    @Test
    @DisplayName("普通文本与数字原样返回，不做任何改写")
    void normalText_shouldPassThrough() {
        assertEquals("gpt-4o", CsvSanitizer.sanitize("gpt-4o"));
        assertEquals("normal trace id", CsvSanitizer.sanitize("normal trace id"));
        assertEquals("2026-12-04T21:00:00Z", CsvSanitizer.sanitize("2026-12-04T21:00:00Z"));
        assertEquals("", CsvSanitizer.sanitize(""));
        assertNull(CsvSanitizer.sanitize(null));
    }

    @Test
    @DisplayName("中间位置的危险字符不受影响（只防前缀公式）")
    void midStringDangerousChars_shouldPassThrough() {
        assertEquals("a=b", CsvSanitizer.sanitize("a=b"));
        assertEquals("key-1", CsvSanitizer.sanitize("key-1"));
    }
}
