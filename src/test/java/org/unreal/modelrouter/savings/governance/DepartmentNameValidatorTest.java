package org.unreal.modelrouter.savings.governance;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3.2 H9 收窄卡：组织维账号数据治理测试（验收①②③）.
 */
@DisplayName("T3.2 组织维数据治理测试")
class DepartmentNameValidatorTest {

    private final DepartmentNameValidator validator = new DepartmentNameValidator();

    @Test
    @DisplayName("验收①：合法部门名与空值放行（空=不参与部门维）")
    void validAndEmptyPass() {
        assertTrue(validator.validate(null).valid());
        assertTrue(validator.validate("  ").valid());
        assertTrue(validator.validate("研发一部").valid());
        assertTrue(validator.validate(" R&D ").valid());
    }

    @Test
    @DisplayName("验收②：dept: 内部前缀冲突拒绝（holder 纪律）")
    void internalPrefixRejected() {
        assertFalse(validator.validate("dept:研发").valid());
        assertNull(validator.normalizeForBackfill("dept:研发"));
    }

    @Test
    @DisplayName("冒号键污染与超长拒绝；回填清洗归一为 null")
    void colonAndLengthRejected() {
        assertFalse(validator.validate("研发:一部").valid());
        assertNull(validator.normalizeForBackfill("研发:一部"));
        assertFalse(validator.validate("a".repeat(129)).valid());
        assertNull(validator.normalizeForBackfill("a".repeat(129)));
    }

    @Test
    @DisplayName("回填清洗：合法值 trim 后返回")
    void backfillTrimsValid() {
        assertTrue("研发一部".equals(validator.normalizeForBackfill("  研发一部  ")));
    }
}
