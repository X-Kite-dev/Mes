package com.kitex.mom.mes.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesAssemblyReworkSwapCommand;
import com.kitex.mom.mes.dto.MesComponentAssemblyCommand;
import com.kitex.mom.mes.service.impl.MesComponentAssemblyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 工单派工、工站与 PDA 共用的装配入口。读者与现场操作员分别授权。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesComponentAssembly")
@Tag(name = "组件装配追溯")
public class MesComponentAssemblyController {

	private static final String READ =
			"@pms.hasPermission('mesTaskArrange:show','mesTaskReport:show','mesTaskReport:report','mesStationPass:report')";

	private static final String OPERATE = "@pms.hasPermission('mesTaskReport:report','mesStationPass:report')";

	private final MesComponentAssemblyService service;

	/** 只读核对选中派工的装配、原历史和本人原号权限。 */
	@GetMapping("/entry")
	@Operation(summary = "核对派工组件装配入口")
	@PreAuthorize(READ)
	public R<MesComponentAssemblyCommand.Entry> entry(@RequestParam String arrangeId) {
		return R.ok(service.entry(arrangeId));
	}

	/** 以实际派工和总成读冻结槽位、当前部件及关联报工。 */
	@GetMapping("/workbench")
	@Operation(summary = "读取派工装配槽位和当前部件")
	@PreAuthorize(READ)
	public R<JsonNode> workbench(@RequestParam String arrangeId,
			@RequestParam(required = false) String parentSerial) {
		return R.ok(service.workbench(arrangeId, parentSerial));
	}

	/** 按当前槽位及实扫码读取符合原工程的整件投料或放行半成品。 */
	@GetMapping("/candidates")
	@Operation(summary = "查找扫码组件的真实投料或子件来源")
	@PreAuthorize(OPERATE)
	public R<JsonNode> candidates(@RequestParam String arrangeId, @RequestParam String parentSerial,
			@RequestParam String slotCode, @RequestParam String componentSerial) {
		return R.ok(service.candidates(arrangeId, parentSerial, slotCode, componentSerial));
	}

	/** 由当前工位人员提交真实交接或装卸动作。 */
	@PostMapping("/execute")
	@Operation(summary = "交接、安装、拆下或更换组件")
	@PreAuthorize(OPERATE)
	public R<JsonNode> execute(@RequestBody MesComponentAssemblyCommand command) {
		return R.ok(service.execute(command));
	}

	/** 从当前批准槽位读新件的实际投料候选。 */
	@GetMapping("/rework-swap/candidates")
	@Operation(summary = "读取返工换件的新件投料候选")
	@PreAuthorize(OPERATE)
	public R<JsonNode> reworkSwapCandidates(@RequestParam String arrangeId, @RequestParam String parentSerial,
			@RequestParam String previousInstallationId, @RequestParam String newSerial) {
		return R.ok(service.reworkSwapCandidates(arrangeId, parentSerial, previousInstallationId, newSerial));
	}

	/** 保存正式换件准备，新件实际实耗与旧件隔离随返工报工入账。 */
	@PostMapping("/rework-swap/prepare")
	@Operation(summary = "按原码核对返工换件")
	@PreAuthorize(OPERATE)
	public R<JsonNode> prepareReworkSwap(@RequestBody MesAssemblyReworkSwapCommand command) {
		return R.ok(service.prepareReworkSwap(command));
	}

	/** 取消待报工的原准备并释放对应新件投料。 */
	@PostMapping("/rework-swap/cancel")
	@Operation(summary = "取消返工换件准备")
	@PreAuthorize(OPERATE)
	public R<JsonNode> cancelReworkSwap(@RequestBody MesAssemblyReworkSwapCommand.Cancel command) {
		return R.ok(service.cancelReworkSwap(command));
	}

	/** 仅本人按原号查实际准备、已换件或取消回执。 */
	@GetMapping("/rework-swap/receipt")
	@Operation(summary = "按原号查询返工换件进度")
	@PreAuthorize(OPERATE)
	public R<JsonNode> reworkSwapReceipt(@RequestParam String requestId) {
		return R.ok(service.reworkSwapReceipt(requestId));
	}

	/** 网络中断后按本人原号恢复。无回执时返回空，不推断失败。 */
	@GetMapping("/receipt")
	@Operation(summary = "按原号恢复本人装配回执")
	@PreAuthorize(OPERATE)
	public R<JsonNode> receipt(@RequestParam String requestId) {
		return R.ok(service.receipt(requestId));
	}

	/** 按总成或组件原码追溯当前工厂的装卸履历。 */
	@GetMapping("/trace")
	@Operation(summary = "按总成或组件序列号追溯")
	@PreAuthorize(READ)
	public R<JsonNode> trace(@RequestParam String serial, @RequestParam String direction,
			@RequestParam(required = false) String beforeId) {
		return R.ok(service.trace(serial, direction, beforeId));
	}

	/** 沿当前在位或指定原报工，以实际安装关系正向或反向读取一层。 */
	@GetMapping("/genealogy")
	@Operation(summary = "读取当前或原报工的装配谱系层级")
	@PreAuthorize(READ)
	public R<JsonNode> genealogy(@RequestParam String serial, @RequestParam String direction,
			@RequestParam(required = false) String reportId, @RequestParam(required = false) String beforeId,
			@RequestParam(required = false) String viaInstallationId) {
		return R.ok(service.genealogy(serial, direction, reportId, beforeId, viaInstallationId));
	}

	/** 以安装行身份读取实际安装、报工、结束动作和原件退回的回执。 */
	@GetMapping("/genealogy/evidence")
	@Operation(summary = "按原安装核对装拆、报工和退回凭证")
	@PreAuthorize(READ)
	public R<JsonNode> genealogyEvidence(@RequestParam String installationId,
			@RequestParam(required = false) String beforeReportId) {
		return R.ok(service.genealogyEvidence(installationId, beforeReportId));
	}
}
