package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.mom.qms.dto.QmsDispositionReturnDTO.*;
import com.kitex.mom.qms.service.impl.QmsDispositionReturnService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 工序处置退回待判，复用质检修订的历史、申请及独立复核岗位权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/disposition/{taskId}/returns")
public class QmsDispositionReturnController {
	private final QmsDispositionReturnService service;

	/** 管理端按原任务分别翻阅处置和退回申请。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:history')")
	public R<Page> page(@PathVariable Long taskId, @RequestParam(defaultValue = "0") long beforeSource,
			@RequestParam(defaultValue = "0") long beforeCase) {
		return R.ok(service.page(taskId, beforeSource, beforeCase));
	}

	/** 现场从原报检翻阅退回履历，须同时拥有读处置数量和查历史的权限。 */
	@GetMapping("/report-history")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')"
			+ " and @pms.hasPermission('procedureTask:history')")
	public R<ReportHistory> reportHistory(@PathVariable Long taskId, @RequestParam String sourceRequestId,
			@RequestParam(defaultValue = "0") long beforeCase) {
		return R.ok(service.reportHistory(taskId, sourceRequestId, beforeCase));
	}

	/** 质检员选原放行处置，按本次申请号提交。 */
	@PostMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:apply')")
	@SysLog("申请工序放行退回")
	public R<Case> apply(@PathVariable Long taskId, @RequestBody Apply command) {
		return R.ok(service.apply(taskId, command));
	}

	/** 由复核岗位查原申请的预计放行、待判及剩余处置类型。 */
	@GetMapping("/{id}/posting-basis")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:review')")
	public R<PostingBasis> postingBasis(@PathVariable Long taskId, @PathVariable Long id) {
		return R.ok(service.postingBasis(taskId, id));
	}

	/** 异岗人员核对当前原件后批准或驳回。 */
	@PostMapping("/{id}/review")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:review')")
	@SysLog("复核工序放行退回")
	public R<Case> review(@PathVariable Long taskId, @PathVariable Long id, @RequestBody Review command) {
		return R.ok(service.review(taskId, id, command));
	}

	/** 已取得实物回执后由质量执行岗登记任务减量。沿同一申请恢复不会再次退库存。 */
	@PostMapping("/{id}/quality-posting")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:execute') and @pms.hasPermission('procedureTask:history')")
	@SysLog("登记工序放行退回质量数量")
	public R<Case> postQuality(@PathVariable Long taskId, @PathVariable Long id) {
		return R.ok(service.postQuality(taskId, id));
	}

	/** 原申请人撤回尚未执行的申请，保留原办理履历。 */
	@PostMapping("/{id}/withdraw")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:apply')")
	@SysLog("撤回工序放行退回申请")
	public R<Case> withdraw(@PathVariable Long taskId, @PathVariable Long id) {
		return R.ok(service.withdraw(taskId, id));
	}
}
