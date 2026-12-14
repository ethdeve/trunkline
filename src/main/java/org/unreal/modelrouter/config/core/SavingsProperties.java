package org.unreal.modelrouter.config.core;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 节降成本（Savings）yml 静态配置载体。
 *
 * <p>《节降成本·开发落地方案》C0.1/C0.4：本类只是 <b>yml 默认值载体</b>，
 * 不是运行时开关读取入口——A/B 类键运行时一律走
 * {@code org.unreal.modelrouter.savings.config.SavingsConfigService}，
 * 只有 C 类（冷生效）键可直接注入本类读取。</p>
 *
 * <p>字段与 C0.4 的 45 键清单对齐（#14 org-quota.inherit 已撤销，不计入）。
 * 未在此声明的键由 {@code SavingsConfigService} 按字符串键回落默认值处理，
 * 后续任务卡按需补充字段，不破坏既有读取路径。</p>
 *
 * @author Trunkline Team
 */
@Data
@ConfigurationProperties(prefix = "trunkline.savings")
public final class SavingsProperties {

    /** 全局路由总闸（A 类，yml 静态默认 false；对应清单 #24 routing.enabled）。 */
    private boolean routingEnabled = false;

    /** 能力下限总闸（A 类，yml 静态默认 false；对应清单 #47 capability-floor.enabled，S1/S5 共用）。 */
    private boolean capabilityFloorEnabled = false;

    /**
     * 降级链价格守卫开关（A 类；对应清单 #7）。
     * yml 静态默认 false（T1.1：无感上线，逐跳行为与改前一致）；
     * 运行时多副本 Redis 故障 fail-safe 独立回 true（fail-closed，见 SavingsConfigService.failSafeBool），
     * 两者分层——静态默认与故障回落方向相反是刻意设计，勿合并。
     */
    private boolean fallbackPriceGuardEnabled = false;

    /** 功能级 kill switch（A 类枚举，yml 静态默认 LIVE；对应清单 #13）。 */
    private String killSwitchFeature = "LIVE";

    /** 分类器实现（C 类，rule / decision-model；对应清单 #4 classifier）。 */
    private String classifier = "rule";

    /** 决策模型端点（S4b，可配置；空表示未配置，不写死任何路径）。 */
    private String classifierEndpoint = "";

    /** 语义缓存双阈值（B 类；对应清单 #2/#3）。 */
    private double cacheSemanticThresholdHigh = 0.93d;
    private double cacheSemanticThresholdLow = 0.85d;

    /** 降级链最大尝试次数（B 类；对应清单 #5）。 */
    private int fallbackMaxFallbackAttempts = 2;

    /** 降级链最大成本比（B 类，需定价；对应清单 #6）。 */
    private BigDecimal fallbackMaxFallbackCostRatio = BigDecimal.ONE;

    /** 净节省守卫阈值（B 类，需定价；对应清单 #16/#17/#18）。 */
    private BigDecimal guardMinSavingRatio = new BigDecimal("0.15");
    private BigDecimal guardMaxTokenInflation = new BigDecimal("0.10");
    private int guardMinPaybackTurns = 2;

    /** 异常检测模式（B 类；对应清单 #9）。 */
    private String anomalyMode = "RULE";

    /** 审批阈值比例（B 类；对应清单 #10）。 */
    private BigDecimal approvalThresholdRatio = new BigDecimal("0.8");

    /** 额度 TTL（B 类；对应清单 #12）。 */
    private int creditTtlHours = 24;

    /** 预算告警阈值百分比（B 类；对应清单 #27）。 */
    private int budgetThresholdPercent = 95;

    /** chargeback markup 比例（B 类，需定价；对应清单 #28）。 */
    private BigDecimal chargebackMarkupRatio = new BigDecimal("0.10");

    /** whitelist 模式（B 类；对应清单 #37）。 */
    private String whitelistMode = "STRICT";

    /** 去重 TTL 秒（B 类；对应清单 #38）。 */
    private int dedupTtlSeconds = 60;

    /** 环路阈值（B 类；对应清单 #39）。 */
    private int loopThreshold = 3;

    /** 成本预检阈值比例（B 类；对应清单 #40）。 */
    private BigDecimal costPreflightThresholdRatio = new BigDecimal("0.8");

    /** 审批自动升级小时（B 类；对应清单 #41）。 */
    private int approvalAutoEscalateHours = 24;

    /** 输入压缩保留轮数（B 类；对应清单 #42）。 */
    private int inputCompressionKeepRecentTurns = 5;

    /** 会话边界缓存热度阈值（B 类；对应清单 #43）。 */
    private double sessionBoundaryCacheHotThreshold = 0.5d;

    /** batch 单批上限（B 类；对应清单 #25）。 */
    private int batchMaxItems = 20;

    /** 语义缓存 enable（C 类；对应清单 #1）。 */
    private boolean cacheSemanticEnabled = false;

    /** 其他 C 类冷生效开关保持默认 false，由各任务卡按需读取。 */
    private boolean anomalyDetectionEnabled = false;
    private boolean costPreflightEnabled = false;
    private boolean downgradeNoticeEnabled = false;
    private boolean healthFirstEnabled = false;
    private boolean inflightDedupEnabled = false;
    private boolean inputCompressionEnabled = false;
    private boolean priceTagEnabled = false;
    private boolean savingAttributionEnabled = false;
    private boolean sessionBoundaryEnabled = false;
    private boolean showbackEnabled = false;
    private boolean healthFirstDropParamsEnabled = false;
    private boolean batchEnabled = false;

    /** 账单价格表版本（C 类；对应清单 #26）。 */
    private String billPriceTableVersion = "latest";

    /** 任务归因开关（C 类；对应清单 #15）。 */
    private boolean taskAttributionEnabled = false;

    /** 厂商/渠道价格路由开关（C 类；对应清单 #23，T4.1）。 */
    private boolean providerPriceRoutingEnabled = false;

    /** Prompt caching 治理开关（C 类；对应清单 #22，T1.4）。 */
    private boolean promptCacheEnabled = false;

    /** 输出预算按任务上限开关（C 类；对应清单 #20，T1.2）。 */
    private boolean outputMaxTokensByTaskEnabled = false;

    /** 输出预算按任务上限映射 taskType → max_tokens（C 类；对应清单 #19 键族，T1.2）。 */
    private Map<String, Integer> outputMaxTokensByTask = new LinkedHashMap<>();

    /** 结构化输出校验开关（C 类；对应清单 #21，T1.2）。 */
    private boolean outputSchemaValidationEnabled = false;
}
