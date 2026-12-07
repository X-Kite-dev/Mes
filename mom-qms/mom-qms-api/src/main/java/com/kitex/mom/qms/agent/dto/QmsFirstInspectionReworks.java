package com.kitex.mom.qms.agent.dto;

import java.util.List;

/**
 * 原派工首检关联的返工和复检，按轮次及协调单顺序返回。
 * @param tenantId 实际授权租户的精确主键文本
 * @param factoryCode 实际检验工厂
 * @param taskId 原过程首检主键文本
 * @param workOrder 原生产工单号
 * @param operation 原工序任务号
 * @param requestId 原首检报检请求号
 * @param records 各笔返工，不合并多轮处理过的同一批数量
 */
public record QmsFirstInspectionReworks(String tenantId, String factoryCode, String taskId, String workOrder,
        String operation, String requestId, List<Item> records) {

    /**
     * @param orderId 返工协调单主键文本
     * @param round 从原首检起算的返工轮次，第一轮为一
     * @param parentId 产生此笔返工的过程检验任务主键文本
     * @param orderRequest 返工协调单的原始请求号，用于复核对应的复检来源
     * @param reworkOrder 车间实际接单的返工工单号，未确认时可空
     * @param quantity 本笔返工的原检验批数量，使用原质检任务的计数口径
     * @param stage 协调单业务阶段，如 MES_CREATED 或 RESULT_SYNC_PENDING
     * @param syncState 复检累计结果回传状态，尚无复检时可空
     * @param childId 已生成的复检任务主键文本，返工未完工时可空
     * @param inspectionState 复检任务的当前办理阶段
     * @param result 复检任务实际登记的判定，尚无结论时可空
     */
    public record Item(String orderId, int round, String parentId, String orderRequest, String reworkOrder,
            int quantity, String stage, String syncState, String childId, String inspectionState, String result) {}
}
