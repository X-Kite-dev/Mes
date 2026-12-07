package com.kitex.mom.wms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Command;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Context;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Preview;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Receipt;
import com.kitex.mom.wms.service.WmsSiteMoveReversalService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 库内移动的独立反向作业，供 Web 和 PDA 使用同一原单、权限及回执。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/wmsMaterialMoveSite/reversal")
@PreAuthorize("isAuthenticated()")
public class WmsSiteMoveReversalController {

	private final WmsSiteMoveReversalService reversals;

	/** 读取实际仓及实名岗位，用于核对终端本机保存的原确认号。 */
	@Operation(summary = "核对反向移库作业身份和仓库")
	@GetMapping("/context")
	public R<Context> context(@RequestParam String warehouseCode) {
		return R.ok(reversals.context(warehouseCode));
	}

	/** 从当前仓所选原移库记录预览实物与原位。 */
	@Operation(summary = "预览原移库复位条件")
	@GetMapping("/preview")
	public R<Preview> preview(@RequestParam String warehouseCode, @RequestParam String originalMoveId) {
		return R.ok(reversals.preview(warehouseCode, originalMoveId));
	}

	/** 由当前实名岗位沿预览所见的同一实际库存办理反向移库。 */
	@Operation(summary = "按原移库和当前实物提交反向移库")
	@PostMapping("/apply")
	public R<Receipt> apply(@RequestBody Command command) {
		return R.ok(reversals.apply(command));
	}

	/** 按一个确切请求号、原移库记录或反向移库记录读取本仓永久回执。 */
	@Operation(summary = "查询反向移库原号回执")
	@GetMapping("/receipt")
	public R<Receipt> read(@RequestParam String warehouseCode, @RequestParam(required = false) String requestId,
			@RequestParam(required = false) String originalMoveId) {
		return R.ok(reversals.read(warehouseCode, requestId, originalMoveId));
	}
}
