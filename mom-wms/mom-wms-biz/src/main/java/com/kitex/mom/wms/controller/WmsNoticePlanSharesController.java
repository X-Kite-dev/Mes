package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesNoticePlanShares;
import com.kitex.mom.wms.service.bill.WmsNoticePlanSharesService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 成品入库通知的来源计划查询。两个入口分别使用原管理端和移动端的仓库授权。 */
@RestController
@RequiredArgsConstructor
public class WmsNoticePlanSharesController {

	private final WmsNoticePlanSharesService shares;

	/** 计划员和仓管员从工单实收详情按原通知核账。 */
	@Operation(summary = "查询成品通知在各来源计划的分摊")
	@GetMapping("/product/inBill/work-order-receipts/{noticeId}/plan-shares")
	public R<MesNoticePlanShares.View> web(@PathVariable Long noticeId, @RequestParam Long taskId) {
		return R.ok(shares.web(noticeId, taskId));
	}

	/** PDA 从已扫码的成品通知核对本次份额及已释放量。 */
	@Operation(summary = "移动收货核对成品通知计划分摊")
	@GetMapping("/app/inBill/notice/{noticeId}/plan-shares")
	public R<MesNoticePlanShares.View> mobile(@PathVariable Long noticeId, @RequestParam Long taskId) {
		return R.ok(shares.mobile(noticeId, taskId));
	}
}
