package com.kitex.mom.mes.dto;

/**
 * QMS 按独立复检和完成世代送出的逐件累计结果。
 *
 * @param caseRequestId 原返工协调单的永久请求号
 * @param completionRequestId 本次真实完工的永久发送号
 * @param completionVersion MES 工单完成版本
 * @param reportId 本轮实际逐件报工 ID
 * @param completionReceiptId QMS 同次新完工收件 ID
 * @param inspectionId 本轮独立复检任务 ID
 * @param resultEventId 本次真实 QMS 结果事件 ID
 * @param sequence 本轮结果事件严格递增序号
 * @param resultFingerprint 本次正式 QMS 结果原文摘要
 * @param conclusion QMS 判定或处置结果
 * @param total 本轮复检实物件数
 * @param usable 累计可流转件数
 * @param handled 累计已处置件数
 */
public record MesPieceReworkEpochResultDTO(String caseRequestId, String completionRequestId, int completionVersion,
        String reportId, String completionReceiptId, String inspectionId, String resultEventId,
        int sequence, String resultFingerprint, String conclusion, int total, int usable, int handled) {
}
