package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesPieceCustody;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Receipt;
import com.kitex.mom.qms.service.impl.QmsPieceCustodyService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Web 和 PDA 共用的逐件返工交接入口。查看沿用检验权限，实物交接另需线边库存维护权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/pieces")
public class QmsPieceCustodyController {

	private static final String WORKSHOP =
			"@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_edit')";

	private final QmsPieceCustodyService custody;

	/** @param canonical 操作员本次复扫的规范单件码 */
	public record Scan(String canonical) {
	}

	/** 从检验任务的单件报工进入对应返工申请。 */
	@GetMapping("/{task}/custody-candidate")
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<Receipt> candidate(@PathVariable long task, @RequestParam long report, @RequestParam String canonical) {
		return R.ok(custody.candidate(task, report, canonical));
	}

	/** 查询本件当前保管情况或历史退回凭证。 */
	@GetMapping("/{task}/{piece}/rework-request/{request}/custody")
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<MesPieceCustody.Receipt> read(@PathVariable long task, @PathVariable long piece, @PathVariable String request) {
		return R.ok(custody.read(task, piece, request));
	}

	/** 车间按原申请接件，重扫同申请返回原交接结果。 */
	@PostMapping("/{task}/{piece}/rework-request/{request}/custody/receive")
	@PreAuthorize(WORKSHOP)
	public R<MesPieceCustody.Receipt> receive(@PathVariable long task, @PathVariable long piece,
			@PathVariable String request, @RequestBody Scan scan) {
		return R.ok(custody.receive(task, piece, request, scan.canonical()));
	}

	/** 实物退回质检，保留原接件履历。 */
	@PostMapping("/{task}/{piece}/rework-request/{request}/custody/return")
	@PreAuthorize(WORKSHOP)
	public R<MesPieceCustody.Receipt> giveBack(@PathVariable long task, @PathVariable long piece,
			@PathVariable String request, @RequestBody Scan scan) {
		return R.ok(custody.giveBack(task, piece, request, scan.canonical()));
	}
}
