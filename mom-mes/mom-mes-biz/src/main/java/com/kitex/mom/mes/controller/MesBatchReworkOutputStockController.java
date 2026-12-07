package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkOutputStockDTO.View;
import com.kitex.mom.mes.service.impl.MesBatchReworkOutputStockService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 批返工完工原件的库存下钻入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/rework-output-current")
public class MesBatchReworkOutputStockController {

	private final MesBatchReworkOutputStockService service;

	/**
	 * @param taskId 实际返工工单的精确主键文本
	 * @param requestId 原完工请求号
	 * @param page 当前页码，从 1 起算
	 * @param size 当前页最多返回的产出份额笔数
	 * @return 原完工冻结范围内的当前结果库存核对页
	 */
	@GetMapping
	@Operation(summary = "按批返工完工原件核对当前结果库存")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mesTask:show')"
				+ " and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	public R<View> read(@RequestParam("taskId") String taskId, @RequestParam("requestId") String requestId,
				@RequestParam(name = "page", defaultValue = "1") int page,
				@RequestParam(name = "size", defaultValue = "20") int size) {
		return R.ok(service.read(taskId, requestId, page, size));
	}
}
