package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Completion;
import com.kitex.mom.mes.dto.MesDispositionPreparation.PostingView;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Receipt;
import com.kitex.mom.qms.service.impl.QmsDispositionPreparationLedger;
import com.kitex.mom.qms.service.impl.QmsDispositionPreparationService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 已复核放行退回申请的现场实物准备，查询和办理分别校验历史、执行及中止权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/disposition/{task}/returns/{id}/preparation")
public class QmsDispositionPreparationController {
	private final QmsDispositionPreparationLedger ledger;
	private final QmsDispositionPreparationService service;

	/** 查原申请是否已选定凭证及现场确认进度。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:history')")
	public R<Receipt> state(@PathVariable long task, @PathVariable long id) {
		return R.ok(ledger.read(task, id));
	}

	/** 选择实际凭证，保全原工单并核实数量与下游占用。 */
	@PostMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:execute') and @pms.hasPermission('mesInspectionGenRecord:show')"
			+ " and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@SysLog("保全放行退回实物")
	public R<Receipt> reserve(@PathVariable long task, @PathVariable long id, @RequestParam long proof) {
		return R.ok(service.send(task, id, proof, false));
	}

	/** 质量执行岗确认已保全实物的首次入账，提交结果未知时用原申请恢复。 */
	@PostMapping("/posting")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:execute') and @pms.hasPermission('mesInspectionGenRecord:show')"
			+ " and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@SysLog("签发放行退回实物入账")
	public R<PostingView> issue(@PathVariable long task, @PathVariable long id) {
		var posting = service.issuePosting(task, id);
		return R.ok(new PostingView(posting.selection(), SecurityUtils.getUser().getId().toString(), posting));
	}

	/** 核对 MES 已应用回执并办结，原号可重试或回读。 */
	@PostMapping("/complete")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:execute') and @pms.hasPermission('procedureTask:history')"
			+ " and @pms.hasPermission('mesInspectionGenRecord:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@SysLog("办结放行退回并解除保全")
	public R<Completion> complete(@PathVariable long task, @PathVariable long id) {
		return R.ok(service.complete(task, id));
	}

	/** 按已签发的原件恢复入账，签发前的保全不能从此入口执行。 */
	@PostMapping("/posting/recover")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:execute') and @pms.hasPermission('mesInspectionGenRecord:show')"
			+ " and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@SysLog("恢复放行退回实物入账")
	public R<PostingView> recoverPosting(@PathVariable long task, @PathVariable long id) {
		var posting = service.recoverPosting(task, id);
		return R.ok(new PostingView(posting.selection(), SecurityUtils.getUser().getId().toString(), posting));
	}

	/** 含提交结果未知的准备也可按原号解除，须有 MES 永久取消回执。 */
	@PostMapping("/cancel")
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:abort')")
	@SysLog("解除放行退回实物保全")
	public R<Receipt> cancel(@PathVariable long task, @PathVariable long id) {
		return R.ok(service.send(task, id, null, true));
	}
}
