package com.kitex.mom.wms.controller.app;

import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Dispatch;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Eligible;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** PDA 从原仓实际扫码发车间。终端作业权限由此路由核定。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/app/specialMovement/outsourceMoves")
@PreAuthorize("isAuthenticated()")
public class AppOutsourceMoveController {

	private final WmsOutsourceMoveService service;

	/**
	 * @param warehouseCode 原实收仓库编码
	 * @param orderId 原外协申请主键
	 * @return 已核原仓查看和手机作业权限的原件清单
	 */
	@GetMapping("/eligible")
	public R<List<Eligible>> eligible(@RequestParam String warehouseCode, @RequestParam String orderId) {
		return R.ok(service.eligible(warehouseCode, orderId, true));
	}

	/**
	 * @param command PDA 现场扫码、精确数量及稳定原请求
	 * @return 实际出库回执，重投同号同文时保留原结果
	 */
	@PostMapping("/dispatch")
	@SysLog("PDA委外合格原件实发车间")
	public R<Proof> dispatch(@RequestBody Dispatch command) {
		return R.ok(service.dispatch(command, true));
	}
}
