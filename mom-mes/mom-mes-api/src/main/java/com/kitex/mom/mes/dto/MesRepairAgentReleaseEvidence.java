package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 按维修任务归集 MES 当前复产审批、实际开工证据及适用的 PLAN 收件。
 */
public final class MesRepairAgentReleaseEvidence {

    private MesRepairAgentReleaseEvidence() {
    }

    @Data
    @Accessors(chain = true)
    public static class Query {
        @NotBlank
        private String factoryCode;
        @NotBlank
        private String repairTaskId;
    }

    @Data
    @Accessors(chain = true)
    @Schema(description = "同维修任务涉及的停工派工、正式复产审批及独立复工事件")
    public static class Result {
        private String factoryCode;
        private String repairTaskId;
        private LocalDateTime observedAt;
        private Integer affectedStopCount;
        private Integer currentStopCount;
        private Integer approvedCurrentStopCount;
        /**
         * 经 MES 核验实际开工的停工条数。沿用原字段名，包含 PLAN 发件及仅 MES 加工段两类证据。
         */
        private Integer verifiedResumeEventCount;
        /**
         * 仅统计已获 PLAN 收件回执的事件，不代表 PLAN 已完成业务处理。
         */
        private Integer planReceivedEventCount;
        private Boolean releaseApplicable;
        private Boolean allCurrentStopsApproved;
        private String factFingerprint;
        private List<Stop> stops = new ArrayList<>();
        private List<String> dataGaps = new ArrayList<>();
        /**
         * 真实复工与 PLAN 收件独立缺口，不改变复产批准判定。
         */
        private List<String> resumeDataGaps = new ArrayList<>();
        private List<String> evidenceRefs = new ArrayList<>();
    }

    @Data
    @Accessors(chain = true)
    public static class Stop {
        private String stopId;
        private String arrangeCode;
        private String deviceCode;
        private Boolean currentStop;
        private Boolean approved;
        private String latestReleaseId;
        private String latestAction;
        private String recoveryReceiptId;
        /** 适用直接计划收件为 true，无直接计划号为 false，来源待核时为空。 */
        @Schema(description = "本停工是否适用直接 PLAN 收件")
        private Boolean planReceiptApplicable;
        /** 通过核验的复工来源，PLAN_OUTBOX 或 MES_RUN_SEGMENT，未核实为空。 */
        @Schema(description = "核实的实际复工来源")
        private String resumeProofSource;
        /** 同厂真实加工段主键，未核实为空。 */
        @Schema(description = "原复工加工段主键")
        private String resumeSegmentId;
        /** 实际复工时生效的原批准主键，后续审批或撤回不会覆盖它。 */
        @Schema(description = "实际复工时生效的原批准主键")
        private String resumeReleaseId;
        /** 原停工的复工证据待核原因，可空。 */
        @Schema(description = "原停工复工证据待核原因")
        private String resumeEvidenceGap;
        /** 适用直接 PLAN 收件时的原发件主键，只有 MES 加工段时为空。 */
        private String resumeOutboxId;
        /** 原 PLAN 发件合同中的复工事件编码，只有 MES 加工段时为空。 */
        private String resumeEventId;
        /** 已核来源的摘要，原发件使用原载荷指纹，MES 加工段使用原段与批准指纹。 */
        @Schema(description = "已核复工来源摘要")
        private String resumeSourceFingerprint;
        /** 原 MES 加工段开始时间，取自对应工厂的执行事实。 */
        @Schema(description = "原加工作业实际复工时间")
        private LocalDateTime resumedAt;
        private String planDeliveryStatus;
        private String planInboxId;
        private String planEventStatus;
    }
}
