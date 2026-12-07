package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesReworkPiecePosting.Receipt;
import com.kitex.mom.mes.dto.MesReworkPiecePosting.Scan;
import com.kitex.mom.mes.service.impl.MesPiecePostingService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 工序检验任务中由车间办理逐件判退，Web 和 PDA 均使用 MES 原凭证。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/rework-piece-posting/{application}/{request}")
public class MesPiecePostingController {

	private final MesPiecePostingService postings;

	/** 核对本件过账及 PLAN 回写状态。未过账时返回空。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<Receipt> read(@PathVariable long application, @PathVariable String request, @RequestParam String canonical) {
		return R.ok(postings.read(application, request, canonical));
	}

	/** 车间库存岗复扫后执行；质检签发人的身份保留在原指令中。 */
	@PostMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_edit')")
	public R<Receipt> post(@PathVariable long application, @PathVariable String request, @RequestBody Scan scan) {
		return R.ok(postings.post(application, request, scan.canonical()));
	}
}
