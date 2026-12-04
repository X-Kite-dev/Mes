package com.kitex.mom.oms.agent.dto;

import jakarta.validation.constraints.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 销售订单交期答复的受控事实、情景和缺口。
 */
public final class OmsDeliveryPromiseDTO {
    private OmsDeliveryPromiseDTO() {
    }

    @Data
    @Accessors(chain = true)
    public static class Query {
        @NotBlank
        private String factoryCode;
        /**
         * 精确订单入口使用订单跟踪主键文本，避免浏览器长整数精度损失。
         */
        @Pattern(regexp = "[1-9][0-9]{0,18}")
        private String orderTrackId;
        @NotBlank
        @Size(max = 200)
        private String orderCode;
        @Size(max = 200)
        private String productCode;
        /**
         * 明确提供时才从内部就绪日期推导客户候选日期；不传则不猜物流时长。
         */
        @Min(0)
        @Max(30)
        private Integer dispatchLeadDays;
        @Min(1)
        @Max(50)
        private Integer lineLimit = 20;
    }

    @Data
    @Accessors(chain = true)
    public static class Evidence {
        private String toolCode;
        private String metricDefinition;
        private String factoryCode;
        private Boolean orderScoped;
        private String orderTrackId;
        private String orderCode;
        private String productCode;
        private String customerCode;
        private String customerName;
        private LocalDateTime observedAt;
        private Long matchedLineCount;
        private Integer returnedLineCount;
        private String overallPromiseStatus;
        private LocalDate latestCurrentPromisedDate;
        private LocalDate latestCandidatePromiseDate;
        private Boolean candidateComplete;
        private Integer dispatchLeadDays;
        private List<LineAssessment> lines = new ArrayList<>();
        private List<String> recommendedActions = new ArrayList<>();
        /**
         * 固定计算边界，不作为业务缺数。
         */
        private List<String> limitations = new ArrayList<>();
        private List<String> dataGaps = new ArrayList<>();
        private List<String> evidenceRefs = new ArrayList<>();
        /**
         * 排除观察时刻后的权威事实指纹。
         */
        private String factFingerprint;
        private FormalReply latestFormalReply;
        private Boolean truncated;
    }

    /**
     * OMS原交期答复状态机的最近正式记录；Agent不复制或修改该状态。
     */
    @Data
    @Accessors(chain = true)
    public static class FormalReply {
        private String promiseId;
        private String promiseNo;
        private String status;
        private String orderChangeStatus;
        private LocalDateTime readyTime;
        private String replyChannel;
        private String replyReference;
        private LocalDateTime repliedTime;
        /**
         * 已答复候选是否仍与当前订单交付行一致。
         */
        private Boolean currentScheduleMatched;
    }

    @Data
    @Accessors(chain = true)
    public static class LineAssessment {
        /** 销售交付行精确主键，跨浏览器和调查 JSON 保留长整型精度。 */
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
        private Long orderDetailId;
        private String productCode;
        private String productName;
        private String productUnit;
        private LocalDate currentPromisedDate;
        private BigDecimal orderedQuantity;
        private BigDecimal deliveredQuantity;
        private BigDecimal remainingQuantity;
        private BigDecimal netDeliverableQuantity;
        private LocalDate projectedInternalReadyDate;
        private String internalReadyBasis;
        private LocalDate currentDispatchPlanDate;
        private LocalDate candidatePromiseDate;
        /**
         * COMPLETED、ON_TIME_SUPPORTED、LATE_RISK、INTERNAL_DATE_ONLY、BLOCKED、INSUFFICIENT_EVIDENCE。
         */
        private String promiseStatus;
        /**
         * HIGH、MEDIUM、LOW。
         */
        private String confidence;
        /** 当前交付行有返工事实时，按正式成品计划展示本次取证余额与交期风险。 */
        private ReworkReview reworkReview;
        private String overallFulfillmentStatus;
        private String riskLevel;
        private List<Scenario> scenarios = new ArrayList<>();
        private List<String> blockers = new ArrayList<>();
        private List<String> evidenceRefs = new ArrayList<>();
    }

    /**
     * @param scopeState VERIFIED 已核原计划，PARTIAL 数量或覆盖范围待核，SOURCE_GAP 归属待核
     * @param needsReview 本行依靠生产补足时，是否还须核实返工、拒绝或待核数量
     * @param totalPlans 本次已识别的返工计划总数
     * @param plans 本次冻结的计划明细，最多八项，单位同交付行成品
     */
    public record ReworkReview(String scopeState, boolean needsReview, int totalPlans, List<ReworkPlan> plans) {}

    /**
     * @param planId 原生产计划主键文本
     * @param planNo 原生产计划号
     * @param scheduledEnd 原计划排程结束日期
     * @param daysFromPromise 排程结束日减当前承诺日的自然日数，正数为晚
     * @param sent 原计划归属的累计送返量，以下数量均采用十进制文本
     * @param completed 累计返工完工
     * @param released 累计复检放行
     * @param rejected 累计复检拒绝
     * @param inWork 送返减完工
     * @param awaitingInspection 完工减放行、拒绝，未知时为空
     */
    public record ReworkPlan(String planId, String planNo, LocalDate scheduledEnd, Long daysFromPromise,
            String sent, String completed, String released, String rejected, String inWork, String awaitingInspection) {}

    @Data
    @Accessors(chain = true)
    public static class Scenario {
        private String scenarioCode;
        private String scenarioName;
        private LocalDate internalReadyDate;
        private LocalDate customerPromiseDate;
        private BigDecimal supportQuantity;
        private String status;
        private List<String> assumptions = new ArrayList<>();
    }
}
