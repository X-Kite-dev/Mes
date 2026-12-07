package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Entry;
import com.kitex.mom.qms.dto.QmsReworkPieceVerdict.Command;
import com.kitex.mom.qms.dto.QmsReworkPieceVerdict.Receipt;
import com.kitex.mom.qms.service.impl.QmsReworkPieceVerdictService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 已检样本上的单件返工指令，Web 与 PDA 使用同一原申请与质量处置权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/pieces/{task}/{piece}/rework-request/{request}/verdict")
public class QmsReworkPieceVerdictController {

	private static final String QUALITY = "@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')";

	private final QmsReworkPieceVerdictService service;

	/** 按原申请回读指令，尚未签发返回空。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<Receipt> read(@PathVariable long task, @PathVariable long piece, @PathVariable String request) {
		return R.ok(service.read(task, piece, request));
	}

	/** 当前原件的审批路径和关联不合格品单号。 */
	@GetMapping("/approval")
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<Entry> approval(@PathVariable long task, @PathVariable long piece, @PathVariable String request) {
		return R.ok(service.approval(task, piece, request));
	}

	/** 复扫当前保管件，以原申请的依据签发一件返工。 */
	@PostMapping("/sign")
	@PreAuthorize(QUALITY)
	public R<Receipt> sign(@PathVariable long task, @PathVariable long piece, @PathVariable String request,
			@RequestBody Command command) {
		return R.ok(service.sign(task, piece, request, command));
	}

	/** 撤签后保留履历，车间可在原交接单退回实物。 */
	@PostMapping("/revoke")
	@PreAuthorize(QUALITY)
	public R<Receipt> revoke(@PathVariable long task, @PathVariable long piece, @PathVariable String request,
			@RequestBody Command command) {
		return R.ok(service.revoke(task, piece, request, command));
	}
}
