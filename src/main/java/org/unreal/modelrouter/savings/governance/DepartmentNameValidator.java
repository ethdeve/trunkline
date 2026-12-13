/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.savings.governance;

import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.quota.QuotaDimension;

/**
 * 组织维账号数据治理（T3.2，v1.7 收窄卡）.
 *
 * <p>与《额度体系》v2.8 联合评审裁决：OSS v0.3.0 已落地组织维三层额度
 * （{@link QuotaDimension} + DepartmentResolver + ScopeQuotaStore），本卡<b>不新建</b>
 * 任何组织判定/继承设施，只补账号 {@code jwt_accounts.department} 的<b>数据治理</b>
 * ——holder 纪律：部门名不得带 {@link QuotaDimension#DEPARTMENT_PREFIX} 前缀（否则部门桶与
 * 用户桶编码冲突）、不得含冒号（键污染）、长度 ≤128（列宽）。</p>
 *
 * <p>存量回填（历史 department 为 null）由运营脚本按《额度体系》§8 执行，本组件提供
 * 回填值的清洗函数 {@link #normalizeForBackfill}，保证回填数据同样满足 holder 纪律。</p>
 *
 * @author Trunkline Team
 */
@Component
public class DepartmentNameValidator {

    /** 校验结果。 */
    public record Validation(boolean valid, String reason) {
        public static Validation ok() {
            return new Validation(true, null);
        }
        public static Validation reject(final String reason) {
            return new Validation(false, reason);
        }
    }

    /**
     * 校验部门名（创建/编辑账号时调用；空值合法=该账号不参与部门维判定）.
     *
     * @param department 部门名
     * @return 校验结果（valid=true 可入库）
     */
    public Validation validate(final String department) {
        if (department == null || department.isBlank()) {
            return Validation.ok();  // 空表示不参与部门维，零开销跳过
        }
        final String trimmed = department.trim();
        if (trimmed.length() > 128) {
            return Validation.reject("部门名超过 128 字符");
        }
        if (trimmed.startsWith(QuotaDimension.DEPARTMENT_PREFIX)) {
            return Validation.reject("部门名不得保留内部前缀 " + QuotaDimension.DEPARTMENT_PREFIX);
        }
        if (trimmed.contains(":")) {
            return Validation.reject("部门名不得含冒号（键污染）");
        }
        return Validation.ok();
    }

    /**
     * 回填值清洗：非法值归一为 null（不参与部门维），合法值 trim 后返回。
     *
     * @param raw 存量原始值
     * @return 可安全回填的部门名（null 表示不分配）
     */
    public String normalizeForBackfill(final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return validate(raw).valid() ? raw.trim() : null;
    }
}
