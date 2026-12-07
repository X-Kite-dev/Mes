package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Candidate;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Receipt;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.ReceiptPage;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Review;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Submit;
import com.kitex.mom.qms.service.impl.QmsBatchReworkBasisService;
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

/** 原工序检验上的批量返工实物提名、独立复核和原号回执。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/task/{taskId}/batch-rework-basis")
public class QmsBatchReworkBasisController {

	private static final String INSPECTION = "@pms.hasPermission('procedureTask:show')";
	private static final String WORKSHOP = "@pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_edit')";
	private static final String QUALITY = "@pms.hasPermission('procedureTask:handle')";
	private static final String READ = INSPECTION + " and ((" + WORKSHOP + ") or " + QUALITY + ")";

	private final QmsBatchReworkBasisService service;

	/** 读取原检验任务当前可按批次凭证提名的份额。 */
	@GetMapping("/candidates")
	@PreAuthorize(READ)
	public R<List<Candidate>> candidates(@PathVariable long taskId) {
		return R.ok(service.candidates(taskId));
	}

	/** 分页列示原工序任务已提交的实物依据及复核状态。 */
	@GetMapping
	@PreAuthorize(READ)
	public R<ReceiptPage> list(@PathVariable long taskId, @RequestParam(defaultValue = "1") int page,
			@RequestParam(defaultValue = "20") int size) {
		return R.ok(service.list(taskId, page, size));
	}

	/** 回查同任务同请求号的已提交记录，供处理中断后核实。 */
	@GetMapping("/{requestId}")
	@PreAuthorize(READ)
	public R<Receipt> receipt(@PathVariable long taskId, @PathVariable String requestId) {
		return R.ok(service.receipt(taskId, requestId));
	}

	/** 车间提交选择的原报工库存份额及实物凭证，得到原号持久回执。 */
	@PostMapping
	@PreAuthorize(INSPECTION + " and " + WORKSHOP)
	public R<Receipt> submit(@PathVariable long taskId, @RequestBody Submit command) {
		return R.ok(service.submit(taskId, command));
	}

	/** 质检按原号复核已登记的同批实物，回执保存实际复核人和结果。 */
	@PostMapping("/{requestId}/review")
	@PreAuthorize(INSPECTION + " and " + QUALITY)
	public R<Receipt> review(@PathVariable long taskId, @PathVariable String requestId, @RequestBody Review command) {
		return R.ok(service.review(taskId, requestId, command));
	}
}
