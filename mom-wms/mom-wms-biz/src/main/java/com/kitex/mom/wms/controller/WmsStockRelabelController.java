package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Command;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Context;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Preview;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Receipt;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.ReversalCommand;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.ReversalPreview;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.ReversalReceipt;
import com.kitex.mom.wms.service.WmsStockRelabelService;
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

import java.util.List;

/** 本仓单件换码及撤销的操作入口、原号回执和历史查询。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/stockRelabel")
@PreAuthorize("isAuthenticated()")
public class WmsStockRelabelController {

	private final WmsStockRelabelService relabels;

	/** 读取实际组织、库存仓和操作人，用于恢复本机换码原号。 */
	@Operation(summary = "核对单件换码作业身份和仓库")
	@GetMapping("/context")
	public R<Context> context(@RequestParam String warehouseCode) {
		return R.ok(relabels.context(warehouseCode));
	}

	/** 预览已选库存及当前是否可换码。 */
	@Operation(summary = "预览单件换码条件")
	@GetMapping("/preview")
	public R<Preview> preview(@RequestParam String warehouseCode, @RequestParam Long stockId) {
		return R.ok(relabels.preview(warehouseCode, stockId));
	}

	/** 沿精确库存、旧码、新码和原请求号提交换码。 */
	@Operation(summary = "按原实物和原号登记单件换码")
	@PostMapping("/apply")
	public R<Receipt> apply(@RequestBody Command command) {
		return R.ok(relabels.apply(command));
	}

	/** 原号结果未知时核对仓内永久换码回执。 */
	@Operation(summary = "查询原号换码回执")
	@GetMapping("/receipts/{requestId}")
	public R<Receipt> read(@PathVariable String requestId, @RequestParam String warehouseCode) {
		return R.ok(relabels.read(warehouseCode, requestId));
	}

	/** 按所选库存行或精确历史条码显示本仓正式履历。 */
	@Operation(summary = "查询库存行或条码的换码记录")
	@GetMapping("/history")
	public R<List<Receipt>> history(@RequestParam String warehouseCode, @RequestParam(required = false) Long stockId,
			@RequestParam(required = false) String barcode) {
		return R.ok(relabels.history(warehouseCode, stockId, barcode));
	}

	/** 从当前实际库存回查可撤销的最近原换码凭证，含连续换码逐次回退。 */
	@Operation(summary = "查找当前实物可撤销的原换码")
	@GetMapping("/reversal/candidate")
	public R<ReversalPreview> reversalCandidate(@RequestParam String warehouseCode, @RequestParam String stockId) {
		return R.ok(relabels.reversalCandidate(warehouseCode, stockId));
	}

	/** 按原换码事件预览当前实物和原条码，不以同码库存推断来源。 */
	@Operation(summary = "预览原换码的撤销条件")
	@GetMapping("/reversal/preview")
	public R<ReversalPreview> reversalPreview(@RequestParam String warehouseCode,
			@RequestParam String originalRelabelId) {
		return R.ok(relabels.reversalPreview(warehouseCode, originalRelabelId));
	}

	/** 核对两次实扫码后按原件和原请求提交一次撤销。 */
	@Operation(summary = "按实物与原扫码撤销换码")
	@PostMapping("/reversal/apply")
	public R<ReversalReceipt> reversalApply(@RequestBody ReversalCommand command) {
		return R.ok(relabels.reversalApply(command));
	}

	/** 原号或原换码凭证二选一，只查询授权仓内的永久回执。 */
	@Operation(summary = "查询撤销换码的正式回执")
	@GetMapping("/reversal/receipt")
	public R<ReversalReceipt> reversalRead(@RequestParam String warehouseCode,
			@RequestParam(required = false) String requestId, @RequestParam(required = false) String originalRelabelId) {
		return R.ok(relabels.reversalRead(warehouseCode, requestId, originalRelabelId));
	}
}
