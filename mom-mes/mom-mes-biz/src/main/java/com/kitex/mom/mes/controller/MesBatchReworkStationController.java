package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkStationDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkStationDTO.View;
import com.kitex.mom.mes.service.MesTaskArrangeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 核对已正式派工的批返工原件，由原执行员工在指定实际工位签收。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/arrange/{id}/batch-rework-station-receipt")
public class MesBatchReworkStationController {

	private static final String SHOW = "@pms.hasPermission('mesTaskArrange:show')";
	private static final String RECEIVE = "@pms.hasPermission('mesProduceTask:receive')";

	private final MesTaskArrangeService service;

	/** 读取当前派工的到站原件或指定动作已经提交的首次签收回执。 */
	@GetMapping
	@PreAuthorize(SHOW)
	@Operation(summary = "查询批返工到站签收")
	public R<View> read(@PathVariable long id, @RequestParam(required = false) String actionId) {
		return R.ok(service.readBatchStationReceipt(id, actionId));
	}

	/** 按原号确认实际工位和逐笔原件，正常接收和签收回执同事务保存。 */
	@PostMapping(consumes = "application/json")
	@PreAuthorize(SHOW + " and " + RECEIVE)
	@Operation(summary = "原派工员工签收批返工实物")
	public R<View> receive(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "工位点交", () -> service.receiveBatchStation(id, raw));
	}
}
