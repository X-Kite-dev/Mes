package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsReworkPieceDisposition.Detail;
import com.kitex.mom.qms.dto.QmsReworkPieceDisposition.Scan;
import com.kitex.mom.qms.service.impl.QmsProcedureDispositionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 质检处置岗将 MES 已判退的一件登记为正式返工，按原申请跟踪实际工单和复检。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/pieces/{task}/{piece}/rework-request/{request}/disposition")
public class QmsReworkPieceDispositionController {

	private final QmsProcedureDispositionService dispositions;

	/** 实际岗位从同厂原件查询，可恢复应答丢失后的首次处置明细。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<Detail> read(@PathVariable long task, @PathVariable long piece, @PathVariable String request) {
		return R.ok(dispositions.readPiece(task, piece, request));
	}

	/** 复扫原件确认返工一件。创建或回读同一处置与协调请求。 */
	@PostMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')")
	public R<Detail> confirm(@PathVariable long task, @PathVariable long piece, @PathVariable String request,
			@RequestBody Scan scan) {
		return R.ok(dispositions.confirmPiece(task, piece, request, scan.canonical()));
	}
}
