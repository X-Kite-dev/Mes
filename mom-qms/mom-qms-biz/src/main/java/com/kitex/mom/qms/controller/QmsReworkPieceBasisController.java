package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.service.impl.QmsReworkPieceBasisService;
import com.kitex.mom.qms.service.impl.QmsReworkPieceBasisService.View;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 质检员从已登记样本核对、确认及回查逐件返工依据。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/pieces/{task}/{piece}/rework-basis")
public class QmsReworkPieceBasisController {

	private final QmsReworkPieceBasisService service;

	/** 质检查看岗可回读实际组织内最后确认的原件。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	public R<View> receipt(@PathVariable long task, @PathVariable long piece,
			@RequestParam(required = false) String fingerprint) {
		return R.ok(service.receipt(task, piece, fingerprint));
	}

	/** 处置岗从两个域核对所选原件，并取得本次确认所需摘要。 */
	@GetMapping("/preview")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')")
	public R<View> preview(@PathVariable long task, @PathVariable long piece) {
		return R.ok(service.preview(task, piece));
	}

	/** 只接收已阅依据摘要，质量判定、归属计划和数量均从业务原单核实。 */
	@PostMapping("/{fingerprint}")
	@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')")
	public R<View> confirm(@PathVariable long task, @PathVariable long piece, @PathVariable String fingerprint) {
		return R.ok(service.confirm(task, piece, fingerprint));
	}
}
