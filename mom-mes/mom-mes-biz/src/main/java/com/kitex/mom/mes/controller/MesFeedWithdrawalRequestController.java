package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Receipt;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Review;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Submit;
import com.kitex.mom.mes.service.impl.MesFeedWithdrawalRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** 管理原投料撤料申请，从已授权工厂的复核待办核对实物并回读入账流水。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesWarehouseFeed")
@Tag(name = "原投料撤料申请")
public class MesFeedWithdrawalRequestController {

	private final MesFeedWithdrawalRequestService service;

	/** 查当前工厂内可以由本人复核的撤料申请。 */
	@GetMapping("/withdrawals/pending-reviews")
	@Operation(summary = "撤料复核待办")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_view') && @pms.hasPermission('stockFeedJudge:judge')")
	public R<List<Receipt>> pendingReviews(@RequestParam(required = false) Long before) {
		return R.ok(service.pendingReviews(before));
	}

	/** 移动端从投料原行回查各出库来源的申请、数量和取消结果。 */
	@GetMapping("/{feedId}/withdrawals")
	@Operation(summary = "查看原投料的撤料申请")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_view')")
	public R<List<Receipt>> feedHistory(@PathVariable long feedId, @RequestParam(required = false) Long before) {
		return R.ok(service.history(feedId, null, before));
	}

	/** 原投料查询权限可按同一来源续页回查全部申请。 */
	@GetMapping("/{feedId}/outflows/{flowId}/withdrawals")
	@Operation(summary = "查看原出库流水的撤料申请")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_view')")
	public R<List<Receipt>> history(@PathVariable long feedId, @PathVariable long flowId, @RequestParam(required = false) Long before) {
		return R.ok(service.history(feedId, flowId, before));
	}

	/** 车间退料申请人按原流水提交实际要撤的数量。 */
	@PostMapping("/{feedId}/outflows/{flowId}/withdrawals")
	@Operation(summary = "提交撤料申请")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_view') && @pms.hasPermission('stockFeedJudge:submit')")
	public R<Receipt> submit(@PathVariable long feedId, @PathVariable long flowId, @RequestBody Submit command) {
		return R.ok(service.submit(feedId, flowId, command));
	}

	/** 具有退料审核权限的另一名人员核实原实物、批准入账或驳回申请。 */
	@PostMapping("/{feedId}/outflows/{flowId}/withdrawals/{requestId}/review")
	@Operation(summary = "复核原投料撤料申请")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_view') && @pms.hasPermission('stockFeedJudge:judge')")
	public R<Receipt> review(@PathVariable long feedId, @PathVariable long flowId, @PathVariable UUID requestId,
			@RequestBody Review command) {
		return R.ok(service.review(feedId, flowId, requestId, command));
	}

	/** 仅原申请人可以取消，重复提交同一原号可查回取消结果。 */
	@PostMapping("/{feedId}/outflows/{flowId}/withdrawals/{requestId}/cancel")
	@Operation(summary = "取消本人撤料申请")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_view') && @pms.hasPermission('stockFeedJudge:submit')")
	public R<Receipt> cancel(@PathVariable long feedId, @PathVariable long flowId, @PathVariable UUID requestId) {
		return R.ok(service.cancel(feedId, flowId, requestId));
	}
}
