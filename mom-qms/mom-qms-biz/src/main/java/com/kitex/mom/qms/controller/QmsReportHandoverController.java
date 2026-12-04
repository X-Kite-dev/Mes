package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsReportHandover.*;
import com.kitex.mom.qms.service.impl.QmsReportHandoverService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 质检人员在原派工报工上登记、撤回和核对同次报检的实物交接。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/{taskId}/handovers/{arrange}/{report}/{record}")
public class QmsReportHandoverController {
	private static final String SOURCE_ACCESS = "@pms.hasPermission('procedureTask:show')"
			+ " and @pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mesInspectionGenRecord:show')";
	private final QmsReportHandoverService service;

	/** 回查当前报工净交接数与分页回执。 */
	@GetMapping
	@PreAuthorize(SOURCE_ACCESS + " and (@pms.hasPermission('procedureTask:handle')"
			+ " or @pms.hasPermission('mesTaskReportReverse:apply') or @pms.hasPermission('mesTaskReportReverse:review'))")
	public R<View> view(@PathVariable long taskId, @PathVariable long arrange, @PathVariable long report,
			@PathVariable long record, @RequestParam String sourceRequestId, @RequestParam(defaultValue = "0") int before) {
		return R.ok(service.view(taskId, arrange, report, record, sourceRequestId, before));
	}

	/** 返回已提交的实物交接或撤回凭证。相同版本仅可按原办理人和原命令恢复。 */
	@PostMapping
	@PreAuthorize(SOURCE_ACCESS + " and @pms.hasPermission('procedureTask:handle')")
	public R<Entry> submit(@PathVariable long taskId, @PathVariable long arrange, @PathVariable long report,
			@PathVariable long record, @RequestBody Command command) {
		return R.ok(service.submit(taskId, arrange, report, record, command));
	}

	/** 车间签收原质检撤回流水，按原序号恢复后仍返回首次签收时间。 */
	@PostMapping("/returns/{version}/receive")
	@PreAuthorize(SOURCE_ACCESS + " and @pms.hasPermission('mesTaskReportReverse:apply')")
	public R<ReturnReceipt> signReturn(@PathVariable long taskId, @PathVariable long arrange, @PathVariable long report,
			@PathVariable long record, @PathVariable int version, @RequestBody ReturnCommand command) {
		return R.ok(service.signReturn(taskId, arrange, report, record, version, command));
	}
}
