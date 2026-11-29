package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 计划员从已确认的下达回执核对一张 MES 工单。所有数量按工单物料单位返回十进制文本。
 */
public final class MesDispatchedOrderProgressDTO {

    private MesDispatchedOrderProgressDTO() {
    }

    /**
     * @param taskId 原 MES 接单主键
     * @param taskCode 回执上的工单号
     * @param requestId 首次接单请求号
     * @param factoryCode 打开回执时的工厂，服务端复核实名工厂授权
     */
    @Schema(description = "用原接单身份核对工单进度")
    public record Query(Long taskId, String taskCode, String requestId, String factoryCode) {
    }

    /**
     * @param issueId 首次接单请求或冻结分配行中的 PLAN 主键，按十进制文本传输
     * @param issueNo 来源生产计划号
     * @param allocatedQuantity 原计划分配给这张工单的数量
     * @param reportedQuantity 已核实归属该来源的末序有效报工量，尚未核清时为空
     * @param inboundNetQuantity 该来源在本张工单的 MES 入库申请净量，扣除已回写红冲，分配账待核时为空
     */
    @Schema(description = "来源计划在本工单的数量")
    public record Source(String issueId, String issueNo, String allocatedQuantity, String reportedQuantity,
                         String inboundNetQuantity) {
    }

    /**
     * @param id 实际工序任务主键文本
     * @param code 实际工序任务编码
     * @param sequence 工艺顺序，沿用工单冻结顺序
     * @param processCode 工序编码
     * @param processName 工序名称
     * @param routeNodeCode 出生时的路线节点，历史工序可空
     * @param status MES 工序任务当前状态
     * @param noticeQuantity 工序应产量
     * @param completedQuantity 工序完成量
     * @param releasedQuantity MES 工序登记的质量放行量，未登记时为空
     */
    @Schema(description = "工单内的实际工序进度")
    public record Operation(String id, String code, Integer sequence, String processCode, String processName,
                            String routeNodeCode, String status, String noticeQuantity, String completedQuantity,
                            String releasedQuantity) {
    }

    /**
     * 单笔末序报工及当前质量余额。各数量均为原报工单位的十进制文本，无法核实的分量为空。
     * @param reportId 原报工主键
     * @param arrangeCode 报工时的派工单号，历史可空
     * @param reportedAt 原报工发生时刻
     * @param unit 报工物料单位
     * @param status 原报工状态，EFFECTIVE 为有效，REVERSED 为已冲销
     * @param originalQuantity 报工时的原始数量
     * @param effectiveQuantity 扣除纠正及冲销后的产出
     * @param releasedQuantity 当前已放行或免检的数量
     * @param pendingQuantity 当前待判数量
     * @param rejectedQuantity 当前判退数量
     * @param reportMode 原报工冻结的对象模式，历史可空
     * @param channel 原报工渠道，AUTO 为设备、API 为集成、MANUAL 为人工，历史可空
     * @param sourceEventId 本笔设备报工记录的采集事件号，人工报工或历史缺证时为空
     */
    @Schema(description = "整张物理工单的一笔末序报工")
    public record FinalReport(String reportId, String arrangeCode, String reportedAt, String unit, String status,
                              String originalQuantity, String effectiveQuantity, String releasedQuantity,
                              String pendingQuantity, String rejectedQuantity, String channel, String sourceEventId, String reportMode) {
    }

    /**
     * @param tenantId 当前实名租户主键文本
     * @param factoryCode 已授权工厂
     * @param taskId 原接单工单主键
     * @param taskCode 原工单号
     * @param requestId 原接单请求号
     * @param operationId 唯一末序的实际工序任务主键
     * @param operationCode 唯一末序的工序任务号
     * @param reports 该工单本页的末序新产出报工，含已冲销记录
     * @param beforeReportId 下一页起点，末页为空
     */
    @Schema(description = "接单工单末序报工明细，按报工主键倒序")
    public record FinalReportPage(String tenantId, String factoryCode, String taskId, String taskCode,
                                  String requestId, String operationId, String operationCode,
                                  List<FinalReport> reports, String beforeReportId) {
    }

    /**
     * @param wrapCode 初次封箱的箱码
     * @param requestId 原封箱凭证号
     * @param quantity 本笔报工装入该箱的数量，单位同原报工
     */
    @Schema(description = "本笔报工的初封成员")
    public record InitialBox(String wrapCode, String requestId, String quantity) {
    }

    /**
     * @param tenantId 报工所属租户主键文本
     * @param factoryCode 实际工厂
     * @param taskId 原接单工单主键文本
     * @param taskCode 原工单号
     * @param requestId 工单接单号
     * @param operationId 唯一末序工序任务主键文本
     * @param reportId 选中的报工主键文本
     * @param identifier 原报工的单件码或数量容器码
     * @param unit 原报工单位
     * @param effectiveQuantity 本次快照中的有效报工量
     * @param initial 初封时属于本报工的原件，尚无凭证时为空列表
     * @param current 当前在箱、待封和拆出数量；无法核平时带原因
     */
    @Schema(description = "单笔末序报工的初封和当前包装分布")
    public record ReportPackaging(String tenantId, String factoryCode, String taskId, String taskCode, String requestId,
                                  String operationId, String reportId, String identifier, String unit, String effectiveQuantity,
                                  List<InitialBox> initial, MesReportReverseRequestDTO.PackingBalance current) {
    }

    /**
     * @param issueId 原接单或冻结分配中的计划主键文本
     * @param issueNo 来源计划号
     * @param quantity 本笔对该来源的当前有效贡献，单位同原报工；待核或失效时为空
     */
    @Schema(description = "单笔报工在一张计划上的有效份额")
    public record ReportShare(String issueId, String issueNo, String quantity) {
    }

    /**
     * @param tenantId 当前租户主键文本
     * @param factoryCode 已授权的实际工厂
     * @param taskId 生产工单主键文本
     * @param taskCode 生产工单号
     * @param requestId 工单原接单请求号
     * @param operationId 唯一末序任务主键文本
     * @param reportId 所选末序报工主键文本
     * @param originalQuantity 原始报工数量
     * @param effectiveQuantity 本次读取时扣除纠正后的报工量
     * @param state DIRECT 直接归属、ASSIGNED 已核定、UNASSIGNED 待核定、STALE 待重核、REVERSED 已冲销
     * @param shares 全部冻结来源，已核定且无贡献的来源返回零
     */
    @Schema(description = "原工单末序报工及各计划在该笔的核定份额")
    public record ReportShares(String tenantId, String factoryCode, String taskId, String taskCode, String requestId,
                               String operationId, String reportId, String originalQuantity, String effectiveQuantity,
                               String state, List<ReportShare> shares) {
    }

    /**
     * @param tenantId 报工所属的授权租户主键文本
     * @param factoryCode 报工所属工厂
     * @param taskId 实际生产工单主键文本
     * @param taskCode 实际生产工单号
     * @param requestId 工单首次接单请求号
     * @param operationId 本单唯一末序任务主键文本
     * @param operationCode 末序任务编码
     * @param reportId 当前报工主键文本
     * @param inspections 报工质量快照实际引用的检验任务；已核实的空清单表示此笔未引用任务
     */
    @Schema(description = "接单工单的单笔末序报工与原质量依据")
    public record ReportInspections(String tenantId, String factoryCode, String taskId, String taskCode,
                                    String requestId, String operationId, String operationCode, String reportId,
                                    List<MesDispatchReportOutputDTO.Inspection> inspections) {
    }

    /**
     * @param tenantId 读取工单的实名租户主键文本
     * @param factoryCode 实际授权工厂
     * @param taskId 工单主键文本
     * @param taskCode 工单编码
     * @param requestId 原接单请求号
     * @param apsBatchNo 执行批号，普通计划为空
     * @param status 工单当前状态
     * @param reportedQuantity 唯一末序的当前有效报工量，缺证时为空
     * @param inStockQuantity MES 已发入库通知的登记净量，扣除已回写红冲，仓库实收另查 WMS
     * @param pendingInboundQuantity MES 工单账面待申请入库量，按工单单位，实际发送须复核末序报工来源
     * @param observedAt 此次一致性读取的采集时刻，ISO 本地时间
     * @param sources 原工单的来源计划及数量
     * @param operations 原工单的全部工序，按顺序及真实主键排序
     * @param gaps 末序、来源或执行证据尚需核对的原因
     */
    @Schema(description = "一张 MES 原工单的当前执行情况")
    public record View(String tenantId, String factoryCode, String taskId, String taskCode, String requestId,
                       String apsBatchNo, String status, String reportedQuantity, String inStockQuantity,
                       String pendingInboundQuantity, String observedAt, List<Source> sources,
                       List<Operation> operations, List<String> gaps) {
    }
}
