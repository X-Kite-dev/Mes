package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ExecutionTrace;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedTrace;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.StockTrace;
import com.kitex.mom.mes.service.impl.MesPhysicalTransformTraceService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 线边在制品库存的转换原单追溯入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesPhysicalTransform/trace/stocks")
@PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_view')")
public class MesPhysicalTransformTraceController {

	private final MesPhysicalTransformTraceService service;

	/** 核对本厂选定的放行库存和原转换、质量放行及入账凭证。 */
	@Operation(summary = "实物转换放行子库存及原凭证")
	@GetMapping("/{stockId}/released-origin")
	public R<ReleasedTrace> releasedOrigin(@PathVariable String stockId) {
		return R.ok(service.releasedOrigin(stockId));
	}

	/** 分页查看精确库存参与的已入账转换。 */
	@Operation(summary = "在制品库存的转换记录")
	@GetMapping("/{stockId}")
	public R<StockTrace> history(@PathVariable String stockId, @RequestParam(defaultValue = "1") int page,
			@RequestParam(defaultValue = "20") int size) {
		return R.ok(service.history(stockId, page, size));
	}

	/** 从该库存关联的原执行回看实际投入、全部产出及逐笔来源份额。 */
	@Operation(summary = "在制品转换投入产出及原流水")
	@GetMapping("/{stockId}/executions/{executionId}")
	public R<ExecutionTrace> detail(@PathVariable String stockId, @PathVariable String executionId) {
		return R.ok(service.detail(stockId, executionId));
	}
}
