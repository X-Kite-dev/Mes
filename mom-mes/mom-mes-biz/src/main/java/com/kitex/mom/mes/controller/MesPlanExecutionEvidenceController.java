package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesDispatchedOrderProgressDTO;
import com.kitex.mom.mes.dto.MesPlanExecutionEvidenceDTO;
import com.kitex.mom.mes.dto.MesPlanToolingExecution;
import com.kitex.mom.mes.dto.MesSourcePlanOrdersDTO;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.dto.MesReportTravelerDTO;
import com.kitex.mom.mes.service.MesPlanExecutionEvidenceService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 计划业务模块受保护的MES批量只读契约。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesPlanExecution")
public class MesPlanExecutionEvidenceController {
    private final MesPlanExecutionEvidenceService service;

    /** 查看计划和生产工单双权限入口。继续沿 MES 原接单身份核对工序、质量和成品收货。 */
    @GetMapping("/source-orders")
    @PreAuthorize("@pms.hasPermission('pln_plnIssue_view') and @pms.hasPermission('mesTask:show')")
    @Operation(summary = "按来源计划查询 MES 接单工单")
    public R<MesSourcePlanOrdersDTO.Page> sourceOrders(@RequestParam Long issueId, @RequestParam String issueNo,
            @RequestParam String factoryCode, @RequestParam(required = false) Long afterTaskId) {
        return R.ok(service.sourceOrders(issueId, issueNo, factoryCode, afterTaskId));
    }

    /** 计划员凭原回执读取单张工单，服务层另行核对当前租户与工厂权限。 */
    @PostMapping("/order-progress")
    @PreAuthorize("@pms.hasPermission('mesTask:show')")
    @Operation(summary = "按原下达回执查询 MES 工单执行情况")
    public R<MesDispatchedOrderProgressDTO.View> orderProgress(@RequestBody MesDispatchedOrderProgressDTO.Query query) {
        return R.ok(service.orderProgress(query));
    }

    /** 从原 APS 接单和所选实际工序核对领用、扣减与换型。MES 再校验工厂及原工序归属。 */
    @PostMapping("/order-tooling")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskArrange:show')")
    @Operation(summary = "按工单接单回执查询工序工装与换型")
    public R<MesPlanToolingExecution.Page> orderTooling(@RequestBody MesPlanToolingExecution.Query query) {
        return R.ok(service.orderTooling(query));
    }

    /** 持工单、报工查看权限的计划员按原接单身份翻看整单末序报工。 */
    @PostMapping("/order-reports")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show')")
    @Operation(summary = "按接单回执查询末序报工和质量余额")
    public R<MesDispatchedOrderProgressDTO.FinalReportPage> finalReports(
            @RequestBody MesDispatchedOrderProgressDTO.Query query, @RequestParam(required = false) Long beforeReportId) {
        return R.ok(service.finalReports(query, beforeReportId));
    }

    /** 计划员从所选末序报工核对普通流转卡历史，沿用车间过站查看权限。 */
    @PostMapping("/order-reports/{reportId}/traveler")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show')"
            + " and @pms.hasPermission('mesStationPass:view')")
    @Operation(summary = "查看末序流转卡的原过站、班次与同卡履历")
    public R<MesReportTravelerDTO> finalReportTraveler(@RequestBody MesDispatchedOrderProgressDTO.Query query,
            @PathVariable Long reportId, @RequestParam(required = false) Long beforePassId) {
        return R.ok(service.finalReportTraveler(query, reportId, beforePassId));
    }

    /** 持包装查看权限的计划员在原接单范围内查箱单；仓库实收仍经原入库申请鉴权。 */
    @PostMapping("/order-reports/{reportId}/packaging")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mesWrap:show')")
    @Operation(summary = "按末序报工查初封凭证和当前箱内数量")
    public R<MesDispatchedOrderProgressDTO.ReportPackaging> finalReportPackaging(
            @RequestBody MesDispatchedOrderProgressDTO.Query query, @PathVariable("reportId") Long reportId) {
        return R.ok(service.finalReportPackaging(query, reportId));
    }

    /** 计划员从单笔末序报工查看来源份额，沿用报工查看权限。 */
    @PostMapping("/order-reports/{reportId}/sources")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show')")
    @Operation(summary = "核对末序报工的逐计划有效份额")
    public R<MesDispatchedOrderProgressDTO.ReportShares> finalReportShares(
            @RequestBody MesDispatchedOrderProgressDTO.Query query, @PathVariable("reportId") Long reportId) {
        return R.ok(service.finalReportShares(query, reportId));
    }

    /** 具备报检查看权限才可核对原任务，QMS 判定仍由原任务接口鉴权。 */
    @PostMapping("/order-reports/{reportId}/inspections")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show')"
            + " and @pms.hasPermission('mesInspectionGenRecord:show')")
    @Operation(summary = "按接单回执核对单笔末序报工原报检")
    public R<MesDispatchedOrderProgressDTO.ReportInspections> finalReportInspections(
            @RequestBody MesDispatchedOrderProgressDTO.Query query, @PathVariable Long reportId) {
        return R.ok(service.finalReportInspections(query, reportId));
    }

    /** 查看原报工分配只读账，仓库实收仍由 WMS 按实际原仓鉴权。 */
    @PostMapping("/order-reports/{reportId}/inbound")
    @PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show')")
    @Operation(summary = "按接单回执与报工查询成品入库原申请")
    public R<MesReportInboundLedger> finalReportInbound(@RequestBody MesDispatchedOrderProgressDTO.Query query,
            @PathVariable Long reportId, @RequestParam(defaultValue = "1") int page) {
        return R.ok(service.finalReportInbound(query, reportId, page));
    }

    @Inner
    @PostMapping("/internal/query")
    @PreAuthorize("@pms.hasPermission('mesTask:show')")
    @Operation(summary = "来源计划直接/APS分配数量与工序执行证据")
    public R<MesPlanExecutionEvidenceDTO.Evidence> query(@RequestBody MesPlanExecutionEvidenceDTO.Query query) {
        return R.ok(service.query(query));
    }
}
