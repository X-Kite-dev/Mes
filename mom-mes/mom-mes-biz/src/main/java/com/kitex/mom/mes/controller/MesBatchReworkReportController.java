package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO.View;
import com.kitex.mom.mes.service.MesTaskReportService;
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

/** 同厂查看数量批返工的原贡献凭证，原派工员工提交真实待复检产出。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/arrange/{id}/batch-rework-report")
public class MesBatchReworkReportController {

	private static final String SHOW = "@pms.hasPermission('mesTaskArrange:show')";
	private static final String REPORT = "@pms.hasPermission('mesTaskReport:report','mesStationPass:report')";

	private final MesTaskReportService service;

	/** 查询同厂实际派工可报份额及最近回执，原动作号可回读永久凭证。 */
	@GetMapping
	@PreAuthorize(SHOW)
	@Operation(summary = "查询数量批返工报工状态和原回执")
	public R<View> read(@PathVariable long id, @RequestParam(required = false) String actionId) {
		return R.ok(service.readBatchReport(id, actionId));
	}

	/** 工站员工沿真实开工及原实物份额完成原生数量报工。 */
	@PostMapping(consumes = "application/json")
	@PreAuthorize(SHOW + " and " + REPORT)
	@Operation(summary = "工站提交原实物的待复检数量")
	public R<View> report(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "批返工报工", () -> service.reportBatch(id, raw, false));
	}

	/** PDA 沿同一真实工位和原报工入口办理，同时执行冻结移动许可。 */
	@PostMapping(value = "/mobile", consumes = "application/json")
	@PreAuthorize(SHOW + " and " + REPORT)
	@Operation(summary = "按派工冻结策略移动报工")
	public R<View> reportMobile(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "批返工报工", () -> service.reportBatch(id, raw, true));
	}
}
