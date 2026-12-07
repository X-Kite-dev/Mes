package com.kitex.mom.wms.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.Rejected;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Command;
import com.kitex.mom.wms.service.inNotice.WmsOutsourceTerminalHandoverService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 成品仓按原末序交仓实物办理入账与红冲。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/outsourceTerminalHandover")
@PreAuthorize("isAuthenticated()")
public class WmsOutsourceTerminalHandoverController {

	private final WmsOutsourceTerminalHandoverService handovers;

	/** 查询已授权成品仓的待收原件、已实收和红冲原单。 */
	@GetMapping("/desk")
	@Operation(summary = "查询本仓委外末序交仓清单")
	public R<ObjectNode> desk(@RequestParam String warehouseCode, @RequestParam(defaultValue = "1") int page,
			@RequestParam(defaultValue = "20") int size) {
		return R.ok(handovers.desk(warehouseCode, page, size));
	}
	/** 按当前仓和实际原号读取已成交结果。 */
	@GetMapping("/receipt")
	@Operation(summary = "按原号核对委外成品实收或红冲")
	public R<ObjectNode> receipt(@RequestParam String warehouseCode, @RequestParam String requestId) {
		return R.ok(handovers.receipt(warehouseCode, requestId));
	}
	/** 管理端登记实收、红冲申请或独立复核。 */
	@PostMapping("/command")
	@Operation(summary = "办理委外成品实收或红冲")
	public R<ObjectNode> command(@Valid @RequestBody Command command) {
		return apply(command, false);
	}
	/** PDA 的新实收沿仓库手机端开关校验，同号重放仍回原结果。 */
	@PostMapping("/mobile/command")
	@Operation(summary = "移动端办理委外成品实收或红冲")
	public R<ObjectNode> mobileCommand(@Valid @RequestBody Command command) {
		return apply(command, true);
	}

	private R<ObjectNode> apply(Command command, boolean mobile) {
		try {
			return R.ok(handovers.command(command, mobile));
		}
		catch (Rejected rejection) {
			return R.failed(rejection.getMessage());
		}
	}
}
