package org.unreal.modelrouter.savings.governance;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.unreal.modelrouter.config.core.SavingsProperties;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;

/**
 * S3b 输出预算策略（T1.2）：按 {@code serviceType + taskType} 查 {@code max_tokens} 建议上限。
 *
 * <p>输出 token 单价 3–10 倍于输入，控输出优先于压输入。注入原则（验收③）：
 * <b>用户显式设置的 {@code max_tokens} 永不被覆盖</b>——本策略只在
 * {@code maxTokens() == null} 时生效；创作类（creative）只提示不注入（不强加硬上限）；
 * 摘要 / 分类 / 抽取类给硬上限。</p>
 *
 * <p>{@code taskType} 来源：请求头 {@code X-Task-Type}（与 T0.1 归因 header
 * {@code X-Task-Id} / {@code X-Business-Line} / {@code X-Feature} 同款风格）；
 * 未携带或开关关闭时返回 {@code null}（不注入，请求体逐字段不变 = 验收④）。</p>
 *
 * @author Trunkline Team
 */
public final class OutputBudgetPolicy {

    /** 创作类任务：只提示不注入（不强加硬上限）。 */
    public static final String TASK_TYPE_CREATIVE = "creative";

    private static final Logger LOG = LoggerFactory.getLogger(OutputBudgetPolicy.class);

    /** 请求头：任务类型（摘要/分类/抽取/创作等，由调用方声明）。 */
    public static final String TASK_TYPE_HEADER = "X-Task-Type";

    private final ObjectProvider<SavingsProperties> propertiesProvider;

    public OutputBudgetPolicy(final ObjectProvider<SavingsProperties> propertiesProvider) {
        this.propertiesProvider = propertiesProvider;
    }

    /**
     * 查询该任务的建议上限。
     *
     * @param serviceType 服务类型
     * @param taskType    任务类型（header {@code X-Task-Type}，可空）
     * @return 上限值；开关关闭 / 未携带 taskType / creative / 未配置该类型时返回 {@code null}
     */
    public Integer maxTokens(final ModelServiceRegistry.ServiceType serviceType, final String taskType) {
        final SavingsProperties properties = propertiesProvider.getIfAvailable();
        if (properties == null || !properties.isOutputMaxTokensByTaskEnabled()) {
            return null; // 验收④：开关关闭时恒不注入
        }
        if (taskType == null || taskType.isBlank()) {
            return null;
        }
        if (TASK_TYPE_CREATIVE.equalsIgnoreCase(taskType.trim())) {
            // 创作类只提示：不强加硬上限（伪代码语义），留观测即可
            LOG.debug("S3b creative 任务不注入 max_tokens（只提示）: serviceType={}", serviceType);
            return null;
        }
        return properties.getOutputMaxTokensByTask().get(taskType.trim().toLowerCase());
    }

    /** 是否为创作类任务（供挂载点打提示日志）。 */
    public static boolean isCreative(final String taskType) {
        return taskType != null && TASK_TYPE_CREATIVE.equalsIgnoreCase(taskType.trim());
    }
}
