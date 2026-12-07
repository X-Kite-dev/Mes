package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Reconciliation;
import com.kitex.mom.wms.service.special.WmsOutsourceInspectionService;
import com.kitex.mom.wms.service.special.WmsSpecialMovementService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** MES 委外物流联查及 QMS 对原实收库存的精确报检入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/wmsSpecialMovement")
@Tag(name = "委外回货检验")
public class WmsOutsourceInspectionController {

	private final WmsSpecialMovementService movement;
	private final WmsOutsourceInspectionService inspection;

	/**
	 * @param operationId 原 MES 工序任务主键
	 * @return 已核实的实收实发、退回、结案及按原件查询的实际检验进度
	 */
	@GetMapping("/mesOutsource/{operationId}")
	@PreAuthorize("@pms.hasPermission('mesProduceTask:show', 'mesTask:show', 'mesTaskArrange:show')")
	public R<Reconciliation> mesOutsource(@PathVariable("operationId") String operationId) {
		return R.ok(inspection.withResults(movement.reconcileMesOutsource(operationId)));
	}

	/** 质检登记前回读仍受保护的原收货流水及真实库存。 */
	@GetMapping("/outsourceInspection/source/{flowId}")
	@PreAuthorize("@pms.hasPermission('purchaseTask:add')")
	public R<InspectionSource> source(@PathVariable("flowId") String flowId) {
		return R.ok(inspection.source(flowId));
	}

	/** 扫描实际入库单号选原件，按原仓查询授权过滤。 */
	@GetMapping("/outsourceInspection/sources")
	@PreAuthorize("@pms.hasPermission('purchaseTask:add')")
	public R<List<InspectionSource>> sources(@RequestParam("billNo") String billNo) {
		return R.ok(inspection.sources(billNo));
	}
}
