package com.kitex.mom.qms.dto.inspection;

import io.swagger.v3.oas.annotations.media.Schema;

/** 完工撤回后同件新尝试的 MES 到 QMS 业务原件。 */
public final class QmsPieceReworkEpochDTO {

    /** 与原复检同类的来源前缀使新任务继续排除在首次检验指标之外。 */
    public static final String SOURCE_PREFIX = "REWORK-REINSPECTION:";

    /** MES 同一实际报工及完工版本使用的永久尝试号前缀。 */
    public static final String REQUEST_PREFIX = "PIECE-RW-FINISH:";

    private QmsPieceReworkEpochDTO() {}

    /** 识别新尝试的独立复检来源，供工序检验路径拦截旧版结果处理。 */
    public static boolean isEpochSource(String sourceRequestId) {
        return sourceRequestId != null && sourceRequestId.startsWith(SOURCE_PREFIX + REQUEST_PREFIX);
    }

    /**
     * @param caseRequestId 原返工协调请求号
     * @param completionRequestId 新尝试的永久完工请求号
     * @param completionVersion MES 实际工单的本次完工版本
     * @param reportId 本次实际逐件报工 ID
     * @param completionOutboxId MES 本次完工待发原件 ID
     * @param completionFingerprint MES 本次完工原文指纹
     * @param mesTaskCode 实际返工工单编码
     * @param mesProduceTaskCode 本次实际最终工序任务编码
     * @param processCode 实际工序编码
     * @param processName 实际工序名称，可空
     */
    @Schema(description = "撤回后新的逐件返工完工命令")
    public record Command(
            @Schema(description = "原返工协调请求号") String caseRequestId,
            @Schema(description = "新完工请求号") String completionRequestId,
            @Schema(description = "本次完工的 MES 版本") int completionVersion,
            @Schema(description = "本次逐件报工 ID") String reportId,
            @Schema(description = "本次 MES 待发原件 ID") String completionOutboxId,
            @Schema(description = "本次 MES 完工原文指纹") String completionFingerprint,
            @Schema(description = "实际返工工单编码") String mesTaskCode,
            @Schema(description = "最终工序任务编码") String mesProduceTaskCode,
            @Schema(description = "实际工序编码") String processCode,
            @Schema(description = "实际工序名称") String processName) {}

    /**
     * @param phase RECEIVED 表示已正式收件并生成独立复检
     * @param caseRequestId 原返工协调请求号
     * @param completionRequestId 本次永久完工请求号
     * @param completionVersion 本次 MES 完工版本
     * @param receiptId 本次 QMS 完工收件 ID
     * @param inspectionId 本次独立复检任务 ID
     * @param completionFingerprint 本次 MES 完工原文指纹
     */
    @Schema(description = "新尝试的 QMS 完工永久收件")
    public record Receipt(
            @Schema(description = "新尝试收件阶段") String phase,
            @Schema(description = "原返工协调请求号") String caseRequestId,
            @Schema(description = "本次完工请求号") String completionRequestId,
            @Schema(description = "本次 MES 完工版本") int completionVersion,
            @Schema(description = "本次 QMS 收件 ID") String receiptId,
            @Schema(description = "新复检任务 ID") String inspectionId,
            @Schema(description = "本次 MES 完工原文指纹") String completionFingerprint) {}
}
