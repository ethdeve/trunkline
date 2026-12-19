package org.unreal.modelrouter.monitor.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Token 使用量统计 DTO
 * 用于 Token 使用量统计 API 的数据传输
 *
 * @author JAiRouter Team
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public final class TokenUsageStatisticsDTO {

    /**
     * 统计开始时间
     */
    private LocalDateTime startTime;

    /**
     * 统计结束时间
     */
    private LocalDateTime endTime;

    /**
     * 总请求次数（统计窗口内，issue #714）
     *
     * <p>语义为「查询时间范围内 [startTime, endTime] 的请求总数」，
     * 与 successfulRequests / failedRequests 同窗口，三者构成成功率口径：
     * successRate = successfulRequests / totalRequests × 100。
     * 修复前该字段统计的是全表总数（不分窗口），与分子不同窗口导致成功率被稀释。</p>
     */
    @JsonProperty("totalRequests")
    private Long totalRequests;

    /**
     * 成功请求次数
     */
    @JsonProperty("successfulRequests")
    private Long successfulRequests;

    /**
     * 失败请求次数
     */
    @JsonProperty("failedRequests")
    private Long failedRequests;

    /**
     * 总 token 使用量
     */
    @JsonProperty("totalTokens")
    private Long totalTokens;

    /**
     * 总输入 token 数
     */
    @JsonProperty("totalPromptTokens")
    private Long totalPromptTokens;

    /**
     * 总输出 token 数
     */
    @JsonProperty("totalCompletionTokens")
    private Long totalCompletionTokens;

    /**
     * 统计窗口内已定价用量的成交金额合计（¥，BigDecimal 序列化为字符串）。
     *
     * <p>金额公式与「我的账单」一致：按落库时点固化的 O1 成交价快照求和
     * {@code Σ(prompt×输入价 + completion×输出价)/1000}，未定价行（priceMissing
     * 或快照不全）不计入；行集口径与本统计窗口的 token 数一致（与本卡 token 数同源）。
     * {@code null} 表示该窗口无任何已定价用量（未配置价格），前端据此隐藏金额，
     * 绝不显示 ¥0 冒充真实花费。</p>
     */
    @JsonProperty("totalCost")
    private String totalCost;

    /**
     * 统计窗口内已定价用量笔数（priceMissing=false 且快照齐全）。
     * 0 表示尚未配置价格 / 无可计价用量，前端据此决定是否展示金额。
     */
    @JsonProperty("pricedCount")
    private Long pricedCount;

    /**
     * 平均响应时间 (毫秒)
     */
    @JsonProperty("avgResponseTimeMs")
    private Double avgResponseTimeMs;

    /**
     * 成功率
     */
    @JsonProperty("successRate")
    private Double successRate;

    /**
     * 按模型统计
     */
    @JsonProperty("byModel")
    private List<ModelTokenStats> byModel;

    /**
     * 按服务类型统计
     */
    @JsonProperty("byServiceType")
    private List<ServiceTypeStats> byServiceType;

    /**
     * 按提供商统计
     */
    @JsonProperty("byProvider")
    private List<ProviderStats> byProvider;

    /**
     * 按日期统计
     */
    @JsonProperty("byDay")
    private List<DailyStats> byDay;

    /**
     * 按周统计
     */
    @JsonProperty("byWeek")
    private List<WeeklyStats> byWeek;

    /**
     * 按月统计
     */
    @JsonProperty("byMonth")
    private List<MonthlyStats> byMonth;

    /**
     * 按小时统计
     */
    @JsonProperty("byHour")
    private List<HourlyStats> byHour;

    /**
     * 按 API Key 统计（可选）
     */
    @JsonProperty("byApiKey")
    private List<ApiKeyStats> byApiKey;

    /**
     * 按用户统计（可选）
     */
    @JsonProperty("byUser")
    private List<UserStats> byUser;

    /**
     * 模型 Token 统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class ModelTokenStats {
        private String modelName;
        private Long totalTokens;
        private Long promptTokens;
        private Long completionTokens;
        private Long requestCount;
        private Double avgTokensPerRequest;
        /** 该模型已定价用量的成交金额（¥，字符串）；null=该分组无可计价用量（未定价≠¥0） */
        private String cost;
    }

    /**
     * 服务类型统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class ServiceTypeStats {
        private String serviceType;
        private Long totalTokens;
        private Long promptTokens;
        private Long completionTokens;
        private Long requestCount;
        /** 该用途类型已定价用量的成交金额（¥，字符串）；null=该分组无可计价用量 */
        private String cost;
    }

    /**
     * 提供商统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class ProviderStats {
        private String provider;
        private Long totalTokens;
        private Long requestCount;
    }

    /**
     * 日统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class DailyStats {
        private String date;
        private Long totalTokens;
        private Long promptTokens;
        private Long completionTokens;
        private Long requestCount;
        /** 该日已定价用量的成交金额（¥，字符串）；null=该分组无可计价用量 */
        private String cost;
    }

    /**
     * 周统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class WeeklyStats {
        private Integer year;
        private Integer week;
        private Long totalTokens;
        private Long promptTokens;
        private Long completionTokens;
        private Long requestCount;
        private String weekLabel; // 格式化后的周标签，如 "2026-W16"
    }

    /**
     * 月统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class MonthlyStats {
        private Integer year;
        private Integer month;
        private Long totalTokens;
        private Long promptTokens;
        private Long completionTokens;
        private Long requestCount;
        private String monthLabel; // 格式化后的月标签，如 "2026-04"
    }

    /**
     * 小时统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class HourlyStats {
        private Integer hour;
        private Long totalTokens;
        private Long requestCount;
        private String hourLabel; // 格式化后的小时标签，如 "08:00"
    }

    /**
     * API Key 统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class ApiKeyStats {
        private String apiKeyId;
        private Long totalTokens;
        private Long requestCount;
    }

    /**
     * 用户统计
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static final class UserStats {
        private String userId;
        private Long totalTokens;
        private Long requestCount;
        /** 该用户已定价用量的成交金额（¥，字符串）；null=该分组无可计价用量 */
        private String cost;
    }
}
