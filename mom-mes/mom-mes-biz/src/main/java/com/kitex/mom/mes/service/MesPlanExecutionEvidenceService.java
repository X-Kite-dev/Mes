package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesDispatchedOrderProgressDTO;
import com.kitex.mom.mes.dto.MesPlanExecutionEvidenceDTO;
import com.kitex.mom.mes.dto.MesPlanToolingExecution;
import com.kitex.mom.mes.dto.MesSourcePlanOrdersDTO;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.dto.MesReportTravelerDTO;
import com.kitex.mom.mes.entity.MesTaskEntity;

/**
 * 精确来源计划的只读执行证据。
 */
public interface MesPlanExecutionEvidenceService extends IService<MesTaskEntity> {
    /**
     * 同一数据库快照批量读取；超安全边界拒绝，不截断归属数量。
     */
    MesPlanExecutionEvidenceDTO.Evidence query(MesPlanExecutionEvidenceDTO.Query query);

    /**
     * 按原接单号、工单主键及编码读取同一工厂的实时执行情况。
     * @param query 当前工厂及原 MES 接单身份
     * @return 当前一致性快照中的来源份额、各工序及待核原因；身份不符时拒绝读取
     */
    MesDispatchedOrderProgressDTO.View orderProgress(MesDispatchedOrderProgressDTO.Query query);

    /**
     * 沿原接单及实际工序分页核对派工工装和已核定的换型事实。
     * @param query 原接单、工序任务和派工游标
     * @return 同一 MES 快照的现场记录，来源不符时拒绝读取
     */
    MesPlanToolingExecution.Page orderTooling(MesPlanToolingExecution.Query query);

    /**
     * 按原接单身份读取整张工单的末序新产出，多个来源的工单仍按整单展示。
     * @param query 原工单接单回执
     * @param beforeReportId 上页末笔报工主键，首页为空
     * @return 每页最多二十笔，无法定位唯一末序时提示核实
     */
    MesDispatchedOrderProgressDTO.FinalReportPage finalReports(MesDispatchedOrderProgressDTO.Query query, Long beforeReportId);

    /**
     * 从已接单工单的末序普通流转卡报工回查当时的卡码、班次、时间规则和此前的过站。
     * @param query 原工单接单回执与工厂
     * @param reportId 该末序的原报工主键
     * @param beforePassId 上页末条过站主键，首页为空
     * @return 同卡履历，历史没有唯一过站凭证时返回原因
     */
    MesReportTravelerDTO finalReportTraveler(MesDispatchedOrderProgressDTO.Query query, Long reportId, Long beforePassId);

    /**
     * @param query 原接单身份及工厂
     * @param reportId 本工单唯一末序的包装报工主键
     * @return 同一快照中的初封成员、当前去向和实物余额
     */
    MesDispatchedOrderProgressDTO.ReportPackaging finalReportPackaging(MesDispatchedOrderProgressDTO.Query query, Long reportId);

    /**
     * 按所选报工读取直接来源或最新有效核定版本，纠正后旧份额失效。
     * @param query 原工单接单回执
     * @param reportId 所选末序报工主键
     * @return 同一快照中的报工数量、核定状态及各计划的贡献量
     */
    MesDispatchedOrderProgressDTO.ReportShares finalReportShares(MesDispatchedOrderProgressDTO.Query query, Long reportId);

    /**
     * 从原接单回执与末序报工读取质量门实际引用的原报检。
     * @param query 原工单接单回执
     * @param reportId 末序报工主键
     * @return 同一快照核实的报检链接；指纹不符或报工不归属时拒绝读取
     */
    MesDispatchedOrderProgressDTO.ReportInspections finalReportInspections(MesDispatchedOrderProgressDTO.Query query, Long reportId);

    /**
     * 按原工单与唯一末序复核所选报工，再查它的成品入库分配及释放。
     * @param query 原工单接单回执
     * @param reportId 已选择的原报工主键
     * @param page 入库分配页码，从一开始
     * @return 属于该笔报工的分配明细，未申请时为空页
     */
    MesReportInboundLedger finalReportInbound(MesDispatchedOrderProgressDTO.Query query, Long reportId, int page);

    /**
     * 从原计划反查接单工单及分量。批次归属或数量不符时逐张注明原因，读取失败时整页重试。
     * @param issueId 原计划主键
     * @param issueNo 原计划号，与 MES 保存的号码核对
     * @param factoryCode 当前查看计划的工厂
     * @param afterTaskId 上页末张工单主键，首页为空
     * @return 当前组织内已核实的一页接单
     */
    MesSourcePlanOrdersDTO.Page sourceOrders(Long issueId, String issueNo, String factoryCode, Long afterTaskId);
}
