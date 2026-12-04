package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptAttainment;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace;
import com.kitex.mom.wms.service.bill.WmsWorkOrderReceiptTraceService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 计划与生产管理端共用的成品收货原单查询，仓库查看权限由领域服务按实际原仓核验。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/product/inBill")
public class WmsWorkOrderReceiptTraceController {

	private final WmsWorkOrderReceiptTraceService receipts;

	/** 工单入口可逐张翻通知，仓库入口用 noticeId 定位原单，续查流水用 expectedNoticeId 核对翻页对象。 */
	@GetMapping("/work-order-receipts")
	@Operation(summary = "按生产工单核对成品实收与红冲")
	public R<WmsWorkOrderReceiptTrace> trace(@RequestParam Long taskId, @RequestParam String factoryCode,
			@RequestParam(defaultValue = "1") int noticePage, @RequestParam(defaultValue = "1") int movementPage,
			@RequestParam(required = false) Long expectedNoticeId, @RequestParam(required = false) Long noticeId) {
		return R.ok(receipts.read(taskId, factoryCode, noticePage, movementPage, expectedNoticeId, noticeId));
	}

	/** 以原工单核同一仓库快照内的成品通知和委外末序实收，授权或证据不足时标记汇总待核。 */
	@GetMapping("/work-order-receipts/attainment")
	@Operation(summary = "按生产工单核对成品净实收及过账原件")
	public R<WmsWorkOrderReceiptAttainment> attainment(@RequestParam Long taskId, @RequestParam String factoryCode) {
		return R.ok(receipts.attainment(taskId, factoryCode));
	}

	/** 车间按报工原申请打开授权仓通知，按需核对收货容器及实录条码的整单净实收。 */
	@GetMapping("/work-order-receipts/by-request")
	@Operation(summary = "按成品入库原申请核对仓库过账")
	public R<WmsWorkOrderReceiptTrace> byRequest(@RequestParam Long taskId, @RequestParam String factoryCode,
			@RequestParam String mesRequestId, @RequestParam String fingerprint,
			@RequestParam(defaultValue = "1") int movementPage, @RequestParam(required = false) Long expectedNoticeId,
			@RequestParam(required = false) String containerCode, @RequestParam(required = false) String barcode) {
		return R.ok(receipts.readRequest(taskId, factoryCode, mesRequestId, fingerprint, movementPage,
				expectedNoticeId, containerCode, barcode));
	}
}
