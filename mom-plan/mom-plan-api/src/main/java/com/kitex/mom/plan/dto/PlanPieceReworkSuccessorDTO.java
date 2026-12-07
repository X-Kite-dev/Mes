package com.kitex.mom.plan.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** 逐件返工重报后再次完工的 PLAN 正向入账合同。 */
public final class PlanPieceReworkSuccessorDTO {

    private PlanPieceReworkSuccessorDTO() {
    }

    /**
     * @param factoryCode 待发原件的实际工厂
     * @param outboxId MES 再次完工 PLAN 待发原件主键
     * @param completionVersion 本次实际完工世代
     * @param planRequestId 本次发送的永久原号
     */
    public record Command(
            @Schema(description = "实际工厂") @NotBlank @Size(max = 100) String factoryCode,
            @Schema(description = "MES PLAN 发送原件") @NotNull @Positive Long outboxId,
            @Schema(description = "本次完工世代") @NotNull @Positive Integer completionVersion,
            @Schema(description = "本次发送原号") @NotBlank @Size(max = 120) String planRequestId) {
    }

    /**
     * @param outboxId MES 本次发送原件主键文本
     * @param completionVersion 本次实际完工世代
     * @param planRequestId MES 本次发送原号
     * @param callbackRequestId 此件实际 PLAN 回传原号
     * @param receiptId 此件实际 PLAN 正向入账回执主键文本
     * @param issueNo 沿原单件归属的计划号
     */
    public record Receipt(String outboxId, Integer completionVersion, String planRequestId,
                          String callbackRequestId, String receiptId, String issueNo) {
    }
}
