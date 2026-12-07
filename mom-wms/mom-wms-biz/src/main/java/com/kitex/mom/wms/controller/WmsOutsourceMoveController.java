package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Dispatch;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Eligible;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 仓库 Web 实物发往车间，并供车间读取原工序的实际出库凭证。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/wmsSpecialMovement/outsourceMoves")
@PreAuthorize("isAuthenticated()")
public class WmsOutsourceMoveController {

	private final WmsOutsourceMoveService service;

	/**
	 * @param warehouseCode 原实收仓库编码
	 * @param orderId 原外协申请主键
	 * @return 已核原仓查看权限的实收原件及待处置余额
	 */
	@GetMapping("/eligible")
	public R<List<Eligible>> eligible(@RequestParam String warehouseCode, @RequestParam String orderId) {
		return R.ok(service.eligible(warehouseCode, orderId, false));
	}

	/**
	 * @param command 实际出库的原件及现场凭证
	 * @return 本次发车间的实际出库回执，网络异常时按原号重投
	 */
	@PostMapping("/dispatch")
	@SysLog("委外合格原件实发车间")
	public R<Proof> dispatch(@RequestBody Dispatch command) {
		return R.ok(service.dispatch(command, false));
	}

	/**
	 * @param operationId 同厂实际 MES 委外工序主键
	 * @return 当前工厂及实际原仓授权范围内的实物出库回执
	 */
	@GetMapping("/by-operation/{operationId}")
	public R<List<Proof>> byOperation(@PathVariable String operationId) {
		return R.ok(service.byOperation(operationId));
	}

	/**
	 * @param moveId 实际处置移动主键
	 * @return 同厂原仓的已过账出库凭证
	 */
	@GetMapping("/proof/{moveId}")
	public R<Proof> proof(@PathVariable String moveId) {
		return R.ok(service.proof(moveId));
	}
}
