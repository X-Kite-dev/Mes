package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 计划员按来源计划核对普通、拆批及合批工单时使用的只读结果。 */
public final class MesSourcePlanOrdersDTO {
    private MesSourcePlanOrdersDTO() {
    }

    /**
     * @param taskId MES 工单主键文本
     * @param taskCode 原接单生成的工单号
     * @param requestId 首次接单请求号，供打开执行详情时再次核对
     * @param apsBatchNo APS 执行批号，普通计划下达时为空
     * @param acceptedTime MES 首次建立该工单的业务时间
     * @param acceptedQuantity 整张工单接单量，以产品单位计的十进制文本
     * @param allocatedQuantity 所选来源计划分到这张工单的数量，单位同接单量
     * @param inboundNetQuantity 该工单已向本计划登记的 MES 入库申请净量，扣除已确认退回，来源账缺失或不平时为空
     */
    @Schema(description = "所选计划的一张 MES 接单及其来源份额")
    public record Order(String taskId, String taskCode, String requestId, String apsBatchNo,
                        String acceptedTime, String acceptedQuantity, String allocatedQuantity, String inboundNetQuantity) {
    }

    /**
     * @param taskId 本组织原接单或分配行中保存的工单主键
     * @param reason 未能核实归属或数量的原因
     */
    @Schema(description = "只能回查来源记录、尚不能打开执行详情的工单")
    public record Gap(String taskId, String reason) {
    }

    /**
     * @param tenantId 当前租户主键文本
     * @param factoryCode 已获读权限的实际工厂
     * @param issueId 原生产计划主键文本
     * @param issueNo 原生产计划号，同时核对冻结分配行中的号码
     * @param orders 本页按工单主键升序排列的已确认工单
     * @param gaps 本页需要人工核实的原记录，其他已确认工单可继续查看
     * @param nextAfterTaskId 下一页起点，为空表示本次查询已到最后一张
     */
    @Schema(description = "按来源生产计划分页查看工单")
    public record Page(String tenantId, String factoryCode, String issueId, String issueNo,
                       List<Order> orders, List<Gap> gaps, String nextAfterTaskId) {
    }
}
