package com.kitex.mom.mes.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.service.impl.MesOutsourceTerminalHandoverService;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.Rejected;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Command;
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

/** 在原委外实绩下办理末序实物交仓并核对仓库实际结果。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesOutsource/terminal")
@PreAuthorize("@pms.hasPermission('mes_materialReceipt_view', 'mes_materialReceipt_receive', "
		+ "'mesTaskReport:report', 'mesStationPass:report')")
public class MesOutsourceTerminalHandoverController {

	private final MesOutsourceTerminalHandoverService handovers;

	/** 查询当前工序可交实绩、已有交仓和仓库实收状态。 */
	@GetMapping("/desk")
	@Operation(summary = "核对委外末序可交原件")
	public R<ObjectNode> desk(@RequestParam String operationCode) {
		return R.ok(handovers.desk(operationCode));
	}

	/** 同一办理岗和工序下恢复原动作结果。 */
	@GetMapping("/receipt")
	@Operation(summary = "按原号核对车间交仓结果")
	public R<ObjectNode> receipt(@RequestParam String operationCode, @RequestParam String requestId) {
		return R.ok(handovers.receipt(operationCode, requestId));
	}
	/** 提交整份原件，或取消原申请人尚未被实收的交仓。 */
	@PostMapping("/command")
	@Operation(summary = "提交或取消委外末序交仓")
	public R<ObjectNode> command(@Valid @RequestBody Command command) {
		try {
			return R.ok(handovers.command(command));
		}
		catch (Rejected rejection) {
			return R.failed(rejection.getMessage());
		}
	}
}
