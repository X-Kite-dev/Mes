package com.kitex.mom.plan.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 逐件返工完工撤回时 PLAN 原件冲减的内部合同。
 */
public final class PlanPieceReworkRecallDTO {

    private PlanPieceReworkRecallDTO() {
    }

    public record Command(
            @Schema(description = "实际工厂编码") @NotBlank @Size(max = 100) String factoryCode,
            @Schema(description = "绑定原返工完工的报工主键") @NotNull @Positive Long reportId,
            @Schema(description = "本次三域沿用的撤回原号")
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{16,64}") String withdrawalRequestId,
            @Schema(description = "本件原来源计划号") @NotBlank @Size(max = 100) String issueNo,
            @Schema(description = "原 PLAN 完工入账请求号") @NotBlank @Size(max = 200) String originalPlanRequestId,
            @Schema(description = "原 PLAN 一件完工回执主键") @NotNull @Positive Long originalPlanReceiptId,
            @Schema(description = "原异岗批准申请主键") @NotNull @Positive Long approvalId,
            @Schema(description = "原异岗审批事实摘要")
            @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String approvalFingerprint) {
    }

    public record Receipt(
            @Schema(description = "计划冲减已入账阶段") String phase,
            @Schema(description = "本次冲减的永久撤回原号") String requestId,
            @Schema(description = "原返工报工主键文本") String reportId,
            @Schema(description = "本件原来源计划主键文本") String issueId,
            @Schema(description = "本件原来源计划号") String issueNo,
            @Schema(description = "仍保留的原 PLAN 完工回执主键文本") String positiveReceiptId,
            @Schema(description = "仍保留的原 PLAN 完工请求号") String positiveRequestId,
            @Schema(description = "QMS 正式撤回复检事件主键文本") String qmsCancelEventId,
            @Schema(description = "本次冲减量的十进制文本") String quantityDelta,
            @Schema(description = "首次冲减前的计划完工累计") String completedBefore,
            @Schema(description = "首次冲减后的计划完工累计") String completedAfter,
            @Schema(description = "本次冲减冻结指纹") String commandFingerprint) {
    }
}
