package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.service.impl.MesInspectionTaskReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 工序检验任务查看岗的只读追溯入口；下钻时复核当前工厂及所选原单。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection-tasks/{inspectionId}/reports")
@PreAuthorize("@pms.hasPermission('procedureTask:show')")
public class MesInspectionTaskReportController {

	private final MesInspectionTaskReportService service;

	/** 首页游标为零，后续使用上一页返回的原报工主键。 */
	@GetMapping
	public R<MesInspectionTaskReportService.Page> reports(@PathVariable long inspectionId,
			@RequestParam(defaultValue = "0") long after) {
		return R.ok(service.reports(inspectionId, after));
	}

	/** 从当前工序检验任务按完整单件码读取对应的有效原报工与过站。 */
	@GetMapping("/by-piece")
	public R<MesInspectionTaskReportService.Page> byPiece(@PathVariable long inspectionId,
			@RequestParam String identifier) {
		return R.ok(service.byPiece(inspectionId, identifier));
	}

	/** 同时核验检验任务查看权与 MES 生产工单查看权，仅返回本报工的当前计划份额。 */
	@GetMapping("/{reportId}/plan-sources")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') && @pms.hasPermission('mesTask:show')")
	public R<MesInspectionTaskReportService.PlanSources> planSources(@PathVariable long inspectionId,
			@PathVariable long reportId, @RequestParam(required = false) String identifier,
			@RequestParam(required = false) Long passId) {
		return R.ok(service.planSources(inspectionId, reportId, identifier, passId));
	}

	/** 读取该报检已核实的一笔报工所占用的入库申请，含已红冲的原分配。 */
	@GetMapping("/{reportId}/inbound")
	public R<MesReportInboundLedger> inbound(@PathVariable long inspectionId, @PathVariable long reportId,
			@RequestParam(defaultValue = "1") int page) {
		return R.ok(service.inbound(inspectionId, reportId, page));
	}
}
