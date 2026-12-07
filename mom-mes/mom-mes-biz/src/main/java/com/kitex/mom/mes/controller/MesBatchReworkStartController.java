package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkStartDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkStartDTO.View;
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

/** 由原派工员工沿正式工位点交办理批返工首次实际开工。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/arrange/{id}/batch-rework-start")
public class MesBatchReworkStartController {

	private static final String SHOW = "@pms.hasPermission('mesTaskArrange:show')";
	private static final String START = "@pms.hasPermission('mesProduceTask:start')";

	private final MesTaskArrangeService service;

	/** 查询同厂原派工当前开工资格或实际生产首段的首次原回执。 */
	@GetMapping
	@PreAuthorize(SHOW)
	@Operation(summary = "查询批返工开工原回执")
	public R<View> read(@PathVariable long id, @RequestParam(required = false) String actionId) {
		return R.ok(service.readBatchStart(id, actionId));
	}

	/** 工位端在原接收工位办理真实开工，回执与派工、工序和生产首段同事务提交。 */
	@PostMapping(consumes = "application/json")
	@PreAuthorize(SHOW + " and " + START)
	@Operation(summary = "原接收工位开始批返工生产")
	public R<View> start(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "批返工开工", () -> service.startBatch(id, raw, false));
	}

	/** PDA 沿同一原号和正式开工流程，同时检查出生时冻结的移动执行许可。 */
	@PostMapping(value = "/mobile", consumes = "application/json")
	@PreAuthorize(SHOW + " and " + START)
	@Operation(summary = "按派工冻结策略移动开工")
	public R<View> startMobile(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "批返工开工", () -> service.startBatch(id, raw, true));
	}
}
