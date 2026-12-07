package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.service.impl.MesOutsourceCustodyService;
import com.kitex.mom.mes.service.impl.MesOutsourceService;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Board;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 原 MES 委外工序的正式发起依据及实际仓库账。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesOutsource")
@Tag(name = "工序委外")
public class MesOutsourceController {

	private final MesOutsourceService service;
	private final MesOutsourceCustodyService custody;

	/** 供应商实发、实收、退回及短交沿原工序核账。 */
	@GetMapping("/operations/{operationCode}")
	@PreAuthorize("@pms.hasPermission('mesProduceTask:show','mesTask:show','mesTaskArrange:show')")
	public R<Board> board(@PathVariable String operationCode) {
		return R.ok(service.board(operationCode));
	}

	/** 仍用仓库当前实名及实际仓权限，按正式工序主键核外协发起。 */
	@GetMapping("/origins/{operationId}")
	@PreAuthorize("isAuthenticated()")
	public R<Source> origin(@PathVariable String operationId, @RequestParam String warehouseCode) {
		return R.ok(service.authorize(operationId, warehouseCode));
	}

	/** 原仓实发前用本次仓管员权限核对 MES 原工序仍可接收。 */
	@GetMapping("/origins/{operationId}/custody")
	@PreAuthorize("isAuthenticated()")
	public R<Source> custodyOrigin(@PathVariable String operationId, @RequestParam String warehouseCode) {
		return R.ok(custody.authorizeDispatch(operationId, warehouseCode));
	}
}
