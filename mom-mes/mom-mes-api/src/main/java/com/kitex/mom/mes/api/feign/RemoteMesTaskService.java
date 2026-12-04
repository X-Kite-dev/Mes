package com.kitex.mom.mes.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.common.feign.annotation.NoToken;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.agent.dto.*;
import com.kitex.mom.mes.dto.*;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.vo.MesTaskReportOmsVO;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.SpringQueryMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(contextId = "remoteMesTaskService", value = Constants.Name)
public interface RemoteMesTaskService {

    /** 按 PLAN 已核的原计划回读返工创建、完工、复检归属分录。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/rework-plan")
    R<MesReworkPlanPage> reworkPlan(@RequestBody MesReworkPlanPage.Query query);

    /**
     * 根据生产计划生成生产工单
     *
     * @param receive 计划信息
     * @return R
     */
    @PostMapping("/mesTask/add")
    R<MesTaskIssueReceiptDTO> add(@RequestBody MesTaskReceiveDTO receive);

    /**
     * 用原载荷指纹恢复已接收回执，不创建工单或更改旧订单总量。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesTask/internal/receive-replay")
    R<MesTaskIssueReceiptDTO> recoverReceiveReceipt(
            @RequestBody List<MesTaskReceiveDTO> candidates);

    @InternalCall
    @PostMapping("/mesTask/rework")
    R<String> addRework(@RequestBody MesTaskReceiveDTO receive);

	/** 实名质检人员接续已提交的批返工原件，重复交付回读同一 MES 工单。 */
	@InternalCall(userTokenRequired = true)
	@PostMapping("/mesTask/internal/batch-rework-draft")
	R<String> addBatchReworkDraft(@RequestBody MesBatchReworkDraftDTO.Command command);

    @PostMapping("/mesTask/rework/inspection-result")
    R<Void> syncReworkInspection(@RequestBody MesReworkInspectionResultDTO result);

    /** 按新完成世代和真实 QMS 结果事件交付逐件复检结论。 */
    @InternalCall
    @PostMapping("/mesTask/piece-rework-inspection-result")
    R<Boolean> syncPieceReworkEpochResult(@RequestBody MesPieceReworkEpochResultDTO result);

    /**
     * 独立服务写签名；接收端仍须验签并执行原数量门禁。
     */
    @NoToken
    @PostMapping("/mesTask/internal/rework-inspection-delivery")
    R<Void> deliverReworkInspection(@RequestBody MesReworkInspectionDeliveryDTO delivery);

    /**
     * 收妥普通工序检验原文；applied=false，不代表质量放行。
     */
    @NoToken
    @PostMapping("/mesTask/internal/inspection-event-delivery")
    R<MesInspectionEventReceiptDTO> deliverInspectionEvent(
            @RequestBody MesInspectionEventDeliveryDTO delivery);

    /**
     * 修订执行前置准入/取消/状态；独立签名，不代表质检已改判。
     */
    @NoToken
    @PostMapping("/mesTask/internal/inspection-revision-admission")
    R<MesInspectionRevisionAdmissionDTO> inspectionRevisionAdmission(@RequestBody MesInspectionRevisionDeliveryDTO command);

    @NoToken
    @PostMapping("/mesTask/internal/inspection-revision-execution")
    R<MesInspectionRevisionExecutionReceiptDTO> executeInspectionRevision(@RequestBody MesInspectionRevisionExecutionDTO command);

    /** 收样岗位用当前用户令牌查询原派工报工，按生产、派工和报检查看权限同时核对。 */
    @GetMapping("/mesDispatchHistory/{arrangeId}/report-output/{reportId}/handover-source")
    R<MesDispatchReportOutputDTO.HandoverSource> handoverSource(@PathVariable("arrangeId") String arrangeId,
            @PathVariable("reportId") String reportId);

    /** QMS检验岗按已点收的检验任务和原报检号核对一笔原报工。 */
    @GetMapping("/mesDispatchHistory/{arrangeId}/report-output/{reportId}/quantity-inspection-original")
    R<MesDispatchReportOutputDTO.HandoverSource> quantityInspectionOriginal(@PathVariable("arrangeId") String arrangeId,
            @PathVariable("reportId") String reportId, @RequestParam("inspectionId") String inspectionId,
            @RequestParam("sourceRequestId") String sourceRequestId);

    /** 实名质量人员通过 QMS 的已复核原申请保全或解除指定库存。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesTask/internal/disposition-return-preparation")
    R<MesDispositionPreparation.Receipt> prepareDispositionReturn(@RequestBody MesInspectionRevisionExecutionDTO command);

    /** 由 QMS 按明确的入账动作签发，回执未知时沿同一申请号续投。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesTask/internal/disposition-return-posting")
    R<MesDispositionPreparation.Posting> postDispositionReturn(@RequestBody MesInspectionRevisionExecutionDTO command);

    /** 按 QMS 已入账事件签发办结，MES 核对本地应用后解保，同号可回读。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesTask/internal/disposition-return-completion")
    R<MesDispositionPreparation.Completion> completeDispositionReturn(@RequestBody MesInspectionRevisionExecutionDTO command);

    @PostMapping("/mesTask/quality-disposition")
    R<Void> recordQualityDisposition(@RequestBody MesQualityDispositionDTO command);

    @GetMapping("/mesTask/internal/plan-source-mapping")
    R<MesPlanSourceMappingDTO> planSourceMapping(
            @RequestParam(value = "taskCode", required = false) String taskCode,
            @RequestParam(value = "produceTaskCode", required = false) String produceTaskCode,
            @RequestParam("factoryCode") String factoryCode);

    @PostMapping("/mesTask/internal/plan-withdraw")
    @NoToken
    R<MesPlanWithdrawalDTO.Receipt> withdrawPlan(@RequestBody MesPlanWithdrawalDTO.Command command);

    @GetMapping("/mesTask/internal/source-quantity-mapping")
    R<MesSourceQuantityMappingDTO> sourceQuantityMapping(
            @RequestParam("requestId") String requestId,
            @RequestParam("factoryCode") String factoryCode);

    /**
     * 根据生产订单号查询生产工单最后一道工序的报工记录
     *
     * @param orders 生产订单列表
     * @return R
     */
    @GetMapping("/mesTask/getByOrders")
    R<List<MesTaskReportOmsVO>> getByOrders(@RequestParam("orders") List<String> orders);

    /**
     * 生产情况
     */
    @GetMapping("/mesTask/plan/list")
    R<List<MesTaskEntity>> planMesList(@SpringQueryMap PlanMesQueryDTO planMesQueryDTO);

    /**
     * 根据生产计划单号查询生产工单
     *
     * @param planNo 生产计划单号
     * @return R
     */
    @GetMapping("/mesTask/omsLife")
    R<List<MesTaskEntity>> omsLife(@RequestParam("planNo") String planNo);

    /**
     * 更新生产工单（用于重排后同步计划时间）
     *
     * @param mesTask 工单实体（planNo + planStartDate + planEndDate）
     * @return R
     */
    @PostMapping("/mesTask/update")
    R<Void> update(@RequestBody MesTaskEntity mesTask);

    @InternalCall
    @GetMapping("/mesApsSchedule/internal/operation-states")
    R<MesApsLocalScheduleDTO.StateBundle> apsOperationStates(
            @RequestParam("planNo") String planNo, @RequestParam("factoryCode") String factoryCode);

    @InternalCall
    @PostMapping("/mesApsSchedule/internal/apply")
    R<MesApsLocalScheduleDTO.ApplyReceipt> applyApsLocalSchedule(
            @RequestBody MesApsLocalScheduleDTO.ApplyCommand command);

    /** 以来源计划和实际工厂核缺料重排范围，合批次来源也须查到已接单事实。 */
    @InternalCall(userTokenRequired = true)
    @GetMapping("/mesApsSchedule/internal/shortage-states")
    R<MesApsLocalScheduleDTO.StateBundle> shortageStates(
            @RequestParam("planNo") String planNo, @RequestParam("factoryCode") String factoryCode);

    /** 核对一张 APS 执行批的实际工单、来源份额与逐工序执行状态。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesApsSchedule/internal/shortage-batch-states")
    R<MesApsLocalScheduleDTO.StateBundle> shortageBatchStates(
            @RequestParam("planNo") String planNo, @RequestParam("factoryCode") String factoryCode,
            @RequestBody MesShortageBatchDTO batch);

    /** 缺料发布或回退沿原复核人办理。仅核回执时，MES 查无记录也不得发起新排程。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesApsSchedule/internal/shortage-decision")
    R<MesApsLocalScheduleDTO.ApplyReceipt> applyShortageDecision(
            @RequestBody MesApsLocalScheduleDTO.ApplyCommand command, @RequestParam("receiptOnly") boolean receiptOnly);

    /**
     * 必须转发当前实名令牌，读取原应用账及当前精确计划，不能匿名核销。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesApsPublicationProbe/internal/probe")
    R<MesApsPublicationProbeDTO.Reply> probeApsPublication(
            @RequestBody MesApsPublicationProbeDTO.Query query);

    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesApsPublicationProbe/internal/catalog")
    R<java.util.List<MesApsPublicationProbeDTO.ReceiptRef>> apsPublicationCatalog(
            @RequestBody MesApsPublicationProbeDTO.Scope scope);

    /** 实名只读核对精确原应用账，不重新发送局部排程。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesApsPublicationProbe/internal/audit")
    R<MesApsPublicationProbeDTO.AuditReply> auditApsPublication(
            @RequestBody MesApsPublicationProbeDTO.AuditQuery query);

    @InternalCall
    @PostMapping("/mesDurationEvidence/internal/query")
    R<MesDurationEvidenceDTO.Bundle> durationEvidence(
            @RequestBody MesDurationEvidenceDTO.Query query);

    /**
     * 当前人员在实际工厂范围内查询生产进度权威证据。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/production-progress")
    R<MesProductionProgressDTO.Evidence> productionProgress(
            @RequestBody MesProductionProgressDTO.Query query);

    /**
     * 当前人员在实际工厂范围内冻结生产计划对应的直接及APS合批工单范围。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/plan-task-scope")
    R<MesPlanTaskScopeDTO.Evidence> planTaskScope(@RequestBody MesPlanTaskScopeDTO.Query query);

    /**
     * 当前人员在实际工厂范围内查询报工与质量数量权威证据。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/reporting-analysis")
    R<MesReportingAnalysisDTO.Evidence> reportingAnalysis(
            @RequestBody MesReportingAnalysisDTO.Query query);

    /**
     * 当前人员在实际工厂范围内查询指定工单有效报工对应的实际物料消耗。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/material-consumption")
    R<MesMaterialConsumptionDTO.Evidence> materialConsumption(
            @RequestBody MesMaterialConsumptionDTO.Query query);

    /**
     * 当前人员在实际工厂范围内核对指定工单冻结工艺与工序任务。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/process-conformance")
    R<MesProcessConformanceDTO.Evidence> processConformance(
            @RequestBody MesProcessConformanceDTO.Query query);

    /**
     * 当前人员在实际工厂范围内核对指定工单计划资源与现场执行资源。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/resource-execution-conformance")
    R<MesResourceExecutionConformanceDTO.Evidence> resourceExecutionConformance(
            @RequestBody MesResourceExecutionConformanceDTO.Query query);

    /**
     * 为 IoT 参数取证返回指定工单的实际设备连续生产时间窗。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/process-telemetry-scope")
    R<MesProcessTelemetryScopeDTO.Evidence> processTelemetryScope(
            @RequestBody MesProcessTelemetryScopeDTO.Query query);

    /**
     * IoT 告警或生产任务对应的唯一实际节点和冻结参数范围。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/process-deviation-scope")
    R<MesProcessDeviationScopeDTO.Evidence> processDeviationScope(
            @RequestBody MesProcessDeviationScopeDTO.Query query);

    /**
     * 当前人员在实际工厂范围内查询工序在制与停滞风险权威证据。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/operation-wip")
    R<MesOperationWipDTO.Evidence> operationWip(@RequestBody MesOperationWipDTO.Query query);

    /**
     * 原料物料批次到实际报工和包装标识的受控正向追溯。
     */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesAgentQuery/internal/batch-trace")
    R<MesBatchTraceDTO.Evidence> batchTrace(@RequestBody MesBatchTraceDTO.Query query);
}
