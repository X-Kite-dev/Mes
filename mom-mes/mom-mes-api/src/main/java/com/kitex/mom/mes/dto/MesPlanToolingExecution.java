package com.kitex.mom.mes.dto;

import java.time.LocalDateTime;
import java.util.List;

/** APS 接单工序对应的派工工装领还和正式换型归属。 */
public final class MesPlanToolingExecution {

    private MesPlanToolingExecution() {
    }

    /**
     * @param order 原 MES 接单工单身份和当前工厂
     * @param operationId 工序任务主键
     * @param operationCode 工序任务号，同工单重复时拒绝按编号追溯
     * @param routeNodeCode 原冻结路线节点，历史工序可空
     * @param afterArrangeId 上页最后一个派工主键，首页为空
     */
    public record Query(MesDispatchedOrderProgressDTO.Query order, Long operationId, String operationCode,
            String routeNodeCode, Long afterArrangeId) {
    }

    /**
     * @param tenantId 实际租户主键文本
     * @param factoryCode 实际工厂
     * @param taskId MES 工单主键文本
     * @param taskCode MES 工单号
     * @param requestId 原接单请求号
     * @param operationId 实际工序任务主键文本
     * @param operationCode 实际工序任务号
     * @param routeNodeCode 工单下达时冻结的节点
     * @param observedAt 同一 MES 查询快照的观察时间
     * @param scheduledToolingCodes 已确定给该工序的计划工装
     * @param rows 本页派工现状，按实际派工主键升序
     * @param more 是否有后续派工
     */
    public record Page(String tenantId, String factoryCode, String taskId, String taskCode, String requestId,
            String operationId, String operationCode, String routeNodeCode, LocalDateTime observedAt,
            List<String> scheduledToolingCodes, List<Dispatch> rows, boolean more) {
    }

    /**
     * @param arrangeId 原派工主键文本
     * @param arrangeCode 原派工编号
     * @param shiftCode 班次编码，可空
     * @param status 原派工现状
     * @param worksiteCode 实际工位，未接收时取计划工位
     * @param deviceCode 派工冻结设备，可空
     * @param plannedToolingCodes 该派工冻结的工装实物
     * @param completionVersion MES 当前工装执行轮次，首轮为 0
     * @param toolings 该轮实际领还，未扫码时为空
     * @param changeovers 派工的各笔正式换型归属及核定原件
     */
    public record Dispatch(String arrangeId, String arrangeCode, String shiftCode, String status,
            String worksiteCode, String deviceCode, List<String> plannedToolingCodes, int completionVersion,
            List<Tooling> toolings, List<Changeover> changeovers) {
    }

    /**
     * @param toolingCode 实扫工装编码
     * @param status 已领用、使用中或已归还
     * @param plannedLifeUsage 领用时冻结的预计用量，单位沿原工装计量，精确十进制文本
     * @param actualLifeUsage 完工实扣量，同一工装计量单位，未结算时为空
     * @param checkInTime 本轮扫码确认时间
     * @param startTime 本轮实际开始使用时间
     * @param releaseTime 本轮归还或结算时间
     * @param settlementRequestId MDM 实扣原号，可为同工序另一派工承付的固定扣减
     * @param lifeUnit 原工序冻结的实物寿命计量单位，历史未明确时为空
     * @param fixedChargeArrangeCode 承付固定扣减的原派工，可空
     */
    public record Tooling(String toolingCode, String status, String plannedLifeUsage, String actualLifeUsage,
            LocalDateTime checkInTime, LocalDateTime startTime, LocalDateTime releaseTime, String settlementRequestId,
            String lifeUnit, String fixedChargeArrangeCode) {
    }

    /**
     * @param state 归属状态。批准后返回实绩，无查看权、未安装或事实不明时返回相应状态
     * @param caseId 当前归属或撤销案件主键文本，可空
     * @param executionId 核定关联的物理换型账主键文本，可空
     * @param fromToolingCode 现场原工装或模具，历史未记时为空
     * @param toToolingCode 现场换入工装或模具
     * @param startedAt 原换型账的实际开始时间
     * @param completedAt 原换型账的实际结束时间
     * @param durationSeconds 原换型账登记的秒数
     */
    public record Changeover(String state, String caseId, String executionId, String fromToolingCode,
            String toToolingCode, LocalDateTime startedAt, LocalDateTime completedAt, Long durationSeconds) {
    }
}
