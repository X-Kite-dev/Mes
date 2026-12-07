package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Receipt;
import com.kitex.mom.qms.service.impl.QmsReworkPieceRequestService;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Application;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 工序检验现场从实际样本提交、查看和撤回逐件返工申请。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/pieces/{task}/{piece}/rework-request")
public class QmsReworkPieceRequestController {

	private final QmsReworkPieceRequestService service;

	/** 查看本件最近申请或凭原请求号查询历史单。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<Receipt> read(@PathVariable long task, @PathVariable long piece, @RequestParam(required = false) String request) {
		return R.ok(service.read(task, piece, request));
	}

	/** 以质检员选中的依据发起一件返工，实物与计划由服务端回查。 */
	@PostMapping("/{request}")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')")
	public R<Receipt> submit(@PathVariable long task, @PathVariable long piece, @PathVariable String request,
			@RequestBody Application application) {
		return R.ok(service.submit(task, piece, request, application));
	}

	/** 仅解除本申请的处置占用，留下原申请与撤回记录。 */
	@PostMapping("/{request}/withdraw")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')")
	public R<Receipt> withdraw(@PathVariable long task, @PathVariable long piece, @PathVariable String request) {
		return R.ok(service.withdraw(task, piece, request));
	}
}
