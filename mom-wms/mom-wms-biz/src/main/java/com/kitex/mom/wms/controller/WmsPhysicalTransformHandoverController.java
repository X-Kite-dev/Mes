package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.Cancellation;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.FirstSplitPreview;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.LineageView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.Page;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReceiptPosting;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReversalApplication;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReversalDecision;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReversalView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitLineage;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitPage;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitPosting;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitReceipt;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitReversalApplication;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitReversalView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.View;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.Warehouse;
import com.kitex.mom.wms.service.inNotice.WmsPhysicalTransformHandoverService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 转换产出交仓的专用仓管入口。具体原仓及岗位由服务逐次核权。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/physicalTransformHandover")
@PreAuthorize("isAuthenticated()")
public class WmsPhysicalTransformHandoverController {

	private final WmsPhysicalTransformHandoverService handovers;

	/** 分页查询本仓的待受理、已受理和已结束的原号。 */
	@Operation(summary = "查询转换交仓清单")
	@GetMapping("/page")
	public R<Page> page(@RequestParam String warehouseCode, @RequestParam(defaultValue = "1") int page,
			@RequestParam(defaultValue = "20") int size) {
		return R.ok(handovers.page(warehouseCode, page, size));
	}

	/** 核同一目标仓的持久原号结果。 */
	@Operation(summary = "按原号核对转换交仓凭证")
	@GetMapping("/requests/{requestId}")
	public R<View> read(@PathVariable String requestId, @RequestParam String warehouseCode) {
		return R.ok(handovers.read(warehouseCode, requestId));
	}

	/** 按已经受理的真实交仓原号读取首笔分次实收的来源份额。 */
	@Operation(summary = "预览转换交仓首笔分次实收份额")
	@GetMapping("/requests/{requestId}/split-preview")
	public R<FirstSplitPreview> previewFirstSplit(@PathVariable String requestId, @RequestParam String warehouseCode,
			@RequestParam String quantity) {
		return R.ok(handovers.previewFirstSplit(warehouseCode, requestId, quantity));
	}

	/** 查询本仓原交仓的可核净收、待收余额及原分收凭证。 */
	@Operation(summary = "查询原交仓的分次实收与红冲")
	@GetMapping("/requests/{parent}/split")
	public R<SplitPage> readSplit(@PathVariable String parent, @RequestParam String warehouseCode,
			@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
		return R.ok(handovers.readSplit(warehouseCode, parent, page, size));
	}

	/** 用实际仓、原交仓和本笔实收原号独立核对过账结果。 */
	@Operation(summary = "核对分次实收原号")
	@GetMapping("/requests/{parent}/split/receipts/{receiptRequestId}")
	public R<SplitReceipt> readSplitReceipt(@PathVariable String parent, @PathVariable String receiptRequestId,
			@RequestParam String warehouseCode) {
		return R.ok(handovers.readSplitReceipt(warehouseCode, parent, receiptRequestId));
	}

	/** 按本仓、本交仓原号和实际分收原号核对库存去向。 */
	@Operation(summary = "查询分次实收原件库存去向")
	@GetMapping("/requests/{parent}/split/receipts/{receiptRequestId}/lineage")
	public R<SplitLineage> readSplitLineage(@PathVariable String parent, @PathVariable String receiptRequestId,
			@RequestParam String warehouseCode) {
		return R.ok(handovers.readSplitLineage(warehouseCode, parent, receiptRequestId));
	}

	/** 按本次原号在所选仓库办理实际分收，并返回两侧正式回证。 */
	@Operation(summary = "办理转换交仓分次实收")
	@PostMapping("/requests/{parent}/split/receipts")
	public R<SplitReceipt> receiveSplit(@PathVariable String parent, @RequestBody SplitPosting posting) {
		return R.ok(handovers.receiveSplit(parent, posting));
	}

	/** 以实际分收凭证申请该笔整量红冲。 */
	@Operation(summary = "申请红冲一笔分次实收")
	@PostMapping("/requests/{parent}/split/receipts/{receiptRequestId}/reversals")
	public R<SplitReversalView> requestSplitReversal(@PathVariable String parent, @PathVariable String receiptRequestId,
			@RequestBody SplitReversalApplication application) {
		return R.ok(handovers.requestSplitReversal(parent, receiptRequestId, application));
	}

	/** 按本笔红冲原号查原申请、处理及两侧正式流水。 */
	@Operation(summary = "核对分次实收的红冲原号")
	@GetMapping("/requests/{parent}/split/reversals/{reversalRequestId}")
	public R<SplitReversalView> readSplitReversal(@PathVariable String parent, @PathVariable String reversalRequestId,
			@RequestParam String warehouseCode) {
		return R.ok(handovers.readSplitReversal(warehouseCode, parent, reversalRequestId));
	}

	/** 独立岗位复核或申请人撤回该笔申请，正式红冲沿原实收库存。 */
	@Operation(summary = "处理分次实收红冲申请")
	@PostMapping("/requests/{parent}/split/reversals/{reversalRequestId}/decision")
	public R<SplitReversalView> decideSplitReversal(@PathVariable String parent, @PathVariable String reversalRequestId,
			@RequestBody ReversalDecision decision) {
		return R.ok(handovers.decideSplitReversal(parent, reversalRequestId, decision));
	}

	/** 查询同一已实收原号的本仓库存位置、变动记录及证据缺口。 */
	@Operation(summary = "查询转换实收原件在本仓的流向")
	@GetMapping("/requests/{requestId}/lineage")
	public R<LineageView> readLineage(@PathVariable String requestId, @RequestParam String warehouseCode) {
		return R.ok(handovers.readLineage(warehouseCode, requestId));
	}

	/** 仓管核准接手原申请，记录专用待收交接凭证。 */
	@Operation(summary = "受理转换交仓原申请")
	@PostMapping("/requests/{requestId}/accept")
	public R<View> accept(@PathVariable String requestId, @RequestBody Warehouse warehouse) {
		return R.ok(handovers.accept(warehouse.warehouseCode(), requestId));
	}

	/** 作废未收通知或关闭已全部红回的分收通知，保留 MES 原解除依据。 */
	@Operation(summary = "关闭原转换交仓通知")
	@PostMapping("/requests/{requestId}/cancel")
	public R<View> cancel(@PathVariable String requestId, @RequestBody Cancellation cancellation) {
		return R.ok(handovers.cancel(cancellation.warehouseCode(), requestId, cancellation.reason()));
	}

	/** 扫描同一转换产出，在实际接收仓、库位和容器按原号整笔实收。 */
	@Operation(summary = "按转换交仓原号实收入库")
	@PostMapping("/requests/{requestId}/receive")
	public R<View> receive(@PathVariable String requestId, @RequestBody ReceiptPosting posting) {
		return R.ok(handovers.receive(requestId, posting));
	}

	/** 按实际原仓、交仓原号和红冲原号找回办理凭证。 */
	@Operation(summary = "按原号查询转换实收红冲")
	@GetMapping("/requests/{handover}/reversals/{reverse}")
	public R<ReversalView> readReversal(@PathVariable String handover, @PathVariable String reverse,
			@RequestParam String warehouseCode) {
		return R.ok(handovers.readReversal(warehouseCode, handover, reverse));
	}

	/** 仅对仍具备原样退回资格的实际实收申请整笔红冲。 */
	@Operation(summary = "申请转换实收红冲")
	@PostMapping("/requests/{handover}/reversals")
	public R<ReversalView> requestReversal(@PathVariable String handover, @RequestBody ReversalApplication application) {
		return R.ok(handovers.requestReversal(handover, application));
	}

	/** 异岗通过或驳回，申请人也可办结自己的未复核申请。 */
	@Operation(summary = "处理转换实收红冲申请")
	@PostMapping("/requests/{handover}/reversals/{reverse}/decision")
	public R<ReversalView> decideReversal(@PathVariable String handover, @PathVariable String reverse,
			@RequestBody ReversalDecision decision) {
		return R.ok(handovers.decideReversal(handover, reverse, decision));
	}
}
