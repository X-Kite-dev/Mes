package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesDispositionPreparation.PostingView;
import com.kitex.mom.mes.dto.MesDispositionStockPage;
import com.kitex.mom.mes.dto.MesDispositionStockPosition;
import com.kitex.mom.mes.service.impl.MesDispositionPreparationService;
import com.kitex.mom.mes.service.impl.MesDispositionReturnStockReader;
import com.kitex.mom.mes.service.impl.MesDispositionStockPositionReader;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 质检与车间按原处置核实库存份额及当前占用，供退回复核和执行前查账。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesInspectionEventApplication/dispositions/{inspection}/{event}/{receipt}")
public class MesDispositionStockController {
	private final MesDispositionReturnStockReader sources;
	private final MesDispositionStockPositionReader positions;
	private final MesDispositionPreparationService preparations;

	/** 查所选处置关联的原库存转换，每行返回可由原件证明的数量范围。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('mesInspectionGenRecord:show')")
	public R<MesDispositionStockPage> sources(@PathVariable Long inspection, @PathVariable Long event,
			@PathVariable String receipt, @RequestParam(defaultValue = "0") long after) {
		return R.ok(sources.read(inspection, event, receipt, after));
	}

	/** 查某份转换凭证的原报工与线边库存现状，需要同时具备报工和线边库存查询权限。 */
	@GetMapping("/positions/{proof}")
	@PreAuthorize("@pms.hasPermission('mesInspectionGenRecord:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	public R<MesDispositionStockPosition> position(@PathVariable Long inspection, @PathVariable Long event,
			@PathVariable String receipt, @PathVariable long proof) {
		return R.ok(positions.read(inspection, event, receipt, proof));
	}

	/** 从原处置核指定申请实际退回的报工、库存及当时的数量。 */
	@GetMapping("/postings/{id}")
	@PreAuthorize("@pms.hasPermission('mesInspectionGenRecord:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	public R<PostingView> posting(@PathVariable long inspection, @PathVariable long event,
			@PathVariable String receipt, @PathVariable long id) {
		return R.ok(preparations.readPosting(inspection, event, receipt, id));
	}
}
