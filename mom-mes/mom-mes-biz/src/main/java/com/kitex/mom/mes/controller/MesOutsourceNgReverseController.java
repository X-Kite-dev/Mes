package com.kitex.mom.mes.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesOutsourceNgReverseCommand;
import com.kitex.mom.mes.service.impl.MesOutsourceNgReverseService;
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

/** 三端沿原生产不良隔离办理委外接续原件纠正。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesProductionNg/reversal")
@PreAuthorize("@pms.hasPermission('mesTaskReport:ngCapture','mesTaskReportReverse:view',"
		+ "'mesTaskReportReverse:apply','mesTaskReportReverse:review')")
public class MesOutsourceNgReverseController {

	private final MesOutsourceNgReverseService reversals;

	/** 核对当前组织的原隔离、在办申请和历史动作。 */
	@GetMapping("/desk")
	@Operation(summary = "核对原接续不良隔离能否纠正")
	public R<ObjectNode> desk(@RequestParam String captureId) {
		try {
			return R.ok(reversals.desk(captureId));
		}
		catch (MesOutsourceNgReverseService.Rejected rejection) {
			return R.failed(rejection.getMessage());
		}
	}

	/** 查询同隔离、同原号的已受理动作，供终端恢复未知结果。 */
	@GetMapping("/receipt")
	@Operation(summary = "查询隔离纠正原号回执")
	public R<JsonNode> receipt(@RequestParam String captureId, @RequestParam String requestId) {
		try {
			var value = reversals.receipt(captureId, requestId);
			return R.ok(value == null ? NullNode.getInstance() : value);
		}
		catch (MesOutsourceNgReverseService.Rejected rejection) {
			return R.failed(rejection.getMessage());
		}
	}

	/** 提交申请、异岗复核或本人撤回。业务明确拒绝后由终端展示原原因。 */
	@PostMapping("/command")
	@Operation(summary = "办理委外接续不良隔离纠正")
	public R<ObjectNode> command(@Valid @RequestBody MesOutsourceNgReverseCommand command) {
		try {
			return R.ok(reversals.command(command));
		}
		catch (MesOutsourceNgReverseService.Refused refusal) {
			// 可确认的业务拒绝发生在事务退出之后。与未知结果区分，并回显本次原动作身份。
			return R.ok(JsonNodeFactory.instance.objectNode().put("outcome", "REFUSED")
					.put("captureId", command.captureId()).put("requestId", command.requestId())
					.put("action", command.action().name()).put("applicationId", command.applicationId())
					.put("message", refusal.getMessage()));
		}
		catch (MesOutsourceNgReverseService.Rejected rejection) {
			return R.failed(rejection.getMessage());
		}
	}

}
