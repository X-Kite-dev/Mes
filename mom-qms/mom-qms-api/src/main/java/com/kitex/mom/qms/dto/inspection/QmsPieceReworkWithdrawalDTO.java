package com.kitex.mom.qms.dto.inspection;

import io.swagger.v3.oas.annotations.media.Schema;

/** MES 与 QMS 之间的单件返工完工撤回合同。身份与组织来自原认证请求。 */
public final class QmsPieceReworkWithdrawalDTO {

    private QmsPieceReworkWithdrawalDTO() {}

    /**
     * @param requestId MES 原撤回请求号，重试沿用
     * @param approvalId MES 已审批并发起执行的记录 ID
     * @param caseRequestId QMS 原返工协调请求号
     * @param completionReceiptId QMS 原返工完工收件 ID
     * @param approvalFingerprint MES 审批冻结依据 SHA-256 指纹
     * @param reason 已批准的撤回原因
     */
    @Schema(description = "MES 执行已审批的逐件返工复检撤回")
    public record Command(
            @Schema(description = "MES 原撤回请求号") String requestId,
            @Schema(description = "MES 审批记录 ID") String approvalId,
            @Schema(description = "QMS 原返工协调请求号") String caseRequestId,
            @Schema(description = "QMS 原完工收件 ID") String completionReceiptId,
            @Schema(description = "MES 审批冻结依据指纹") String approvalFingerprint,
            @Schema(description = "已批准的撤回原因") String reason) {}

    /**
     * @param phase 已完成撤回时为 WITHDRAWN，事务内预备结果为 PREPARED
     * @param requestId MES 原撤回请求号
     * @param caseRequestId QMS 原返工协调请求号
     * @param orderId QMS 原返工协调单 ID
     * @param inspectionId QMS 已作废的复检任务 ID
     * @param completionReceiptId QMS 原返工完工收件 ID
     * @param canceledHistoryId 正式复检作废历史 ID
     * @param canceledEventId 不可变复检作废事件 ID
     * @param canceledFingerprint 不可变作废事件指纹
     * @param completedAt QMS 确认撤回的时间，含时区
     */
    @Schema(description = "逐件返工复检撤回回执")
    public record Receipt(
            @Schema(description = "QMS 已办状态") String phase,
            @Schema(description = "MES 原撤回请求号") String requestId,
            @Schema(description = "QMS 原返工协调请求号") String caseRequestId,
            @Schema(description = "QMS 原返工协调单 ID") String orderId,
            @Schema(description = "QMS 已作废的复检任务 ID") String inspectionId,
            @Schema(description = "QMS 原返工完工收件 ID") String completionReceiptId,
            @Schema(description = "正式复检作废历史 ID") String canceledHistoryId,
            @Schema(description = "不可变复检作废事件 ID") String canceledEventId,
            @Schema(description = "不可变作废事件指纹") String canceledFingerprint,
            @Schema(description = "撤回收件确认时间") String completedAt) {}
}
