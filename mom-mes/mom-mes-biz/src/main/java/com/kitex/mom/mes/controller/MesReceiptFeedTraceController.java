package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO;
import com.kitex.mom.mes.dto.MesSubstituteReceiptPage;
import com.kitex.mom.mes.service.impl.MesSubstituteReceiptQuery;
import com.kitex.mom.mes.service.impl.MesReceiptFeedTraceService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 从线边物料交接追溯到生产投料，须同时具备签收与投料查看权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesMaterialReceipt")
public class MesReceiptFeedTraceController {

	private final MesReceiptFeedTraceService trace;
	private final MesSubstituteReceiptQuery substitutes;

	/** 从 MRP 批准行查本厂发料通知和逐笔签收。投料明细仍由原签收入口独立鉴权。 */
	@GetMapping("/substitute-allocations/{mrpId}")
	@PreAuthorize("@pms.hasPermission('plan_planMatMrp_view') && @pms.hasPermission('mes_materialReceipt_view')")
	public R<MesSubstituteReceiptPage> substituteReceipts(@PathVariable long mrpId,
			@RequestParam String reservationNo, @RequestParam String actual,
			@RequestParam(required = false) Long beforeNotice, @RequestParam(required = false) Long beforeReceipt) {
		return R.ok(substitutes.read(mrpId, reservationNo, actual, beforeNotice, beforeReceipt));
	}

	/** 分页回读一笔原签收在当前工厂的去向；冲销行使用被冲销的原签收号。 */
	@GetMapping("/{noticeId}/receipts/{receiptId}/feeds")
	@PreAuthorize("@pms.hasPermission('mes_materialReceipt_view') && @pms.hasPermission('mes_mesWarehouseFeed_view')")
	public R<MesReceiptFeedTraceDTO> feeds(@PathVariable long noticeId, @PathVariable long receiptId,
			@RequestParam(required = false) Long before) {
		return R.ok(trace.read(noticeId, receiptId, before));
	}
}
