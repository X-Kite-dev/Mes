package com.kitex.mom.mes.agent.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 原生产计划可追溯的返工工单分录页，数量为原计划归属份额。
 * @param tenantId 实际租户
 * @param factoryCode 实际工厂
 * @param planId 已核对的计划主键
 * @param planNo 原生产计划号
 * @param productCode 原计划产品
 * @param rows 以返工创建分录主键倒序排列的原单
 * @param more 是否还有更早分录
 */
public record MesReworkPlanPage(String tenantId, String factoryCode, String planId, String planNo,
        String productCode, List<Row> rows, boolean more) {

    /** PLAN 在当前订单行授权范围内解析好的原计划，before 为上一页末条创建分录主键。 */
    public record Query(@NotBlank @Size(max = 100) String factoryCode, @NotNull @Positive Long planId,
            @NotBlank @Size(max = 100) String planNo, @NotBlank @Size(max = 200) String productCode,
            @Positive Long before) {}

    /**
     * @param eventId 原创建分录主键（游标）
     * @param sourceTaskCode 原生产工单
     * @param reworkId 返工工单主键
     * @param reworkCode 返工工单号
     * @param requestId QMS 发起的原返工请求号
     * @param inspectionType 原质检类型
     * @param inspectionId 原质检主键
     * @param reinspectionId MES 收到的复检绑定，可空
     * @param finishedAt 现场返工工单实际完工时间，可空
     * @param sent 本计划原创建份额
     * @param completed MES 本轮净完工份额，待 PLAN 接收时仍保留车间的真实完成量
     * @param released 已应用到 MES 的复检放行份额
     * @param rejected 已应用到 MES 的复检拒绝份额
     * @param awaitingInspection 已完工尚待处置份额，缺少有效归属时为空
     * @param completionVersion 返工工单当前完工版本，首轮为 0，批准冲销进入下一版本
     * @param planSyncState 本轮完工向 PLAN 的待发送、重试、签收或已撤回状态，首轮沿用原合同
     * @param reinspectionSourceRequestId 当前新轮次 QMS 复检任务的正式来源原号，未确认复检时为空
     */
    public record Row(String eventId, String sourceTaskCode, String reworkId, String reworkCode,
            String requestId, String inspectionType, String inspectionId, String reinspectionId,
            LocalDateTime finishedAt, String sent, String completed, String released, String rejected,
            String awaitingInspection, int completionVersion, String planSyncState, String reinspectionSourceRequestId) {}
}
