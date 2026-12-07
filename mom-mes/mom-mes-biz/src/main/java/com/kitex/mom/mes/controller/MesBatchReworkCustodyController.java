package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.Posting;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.View;
import com.kitex.mom.mes.service.impl.MesBatchReworkCustodyService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 原工序检验批量返工批准单的车间接件、退回及同号回执。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/rework/batch-custody/{taskId}/{basisId}")
public class MesBatchReworkCustodyController {

	private static final String INSPECTION = "@pms.hasPermission('procedureTask:show')";
	private static final String WORKSHOP = "@pms.hasPermission('mes_mesWarehouseLiveStock_edit')";
	private static final String QUALITY = "@pms.hasPermission('procedureTask:handle')";

	private final MesBatchReworkCustodyService service;

	/** 车间及质量岗按实际工厂和原批准编号查询当前点交及原人员、原时间。 */
	@GetMapping
	@PreAuthorize(INSPECTION + " and (" + QUALITY + " or " + WORKSHOP + ")")
	public R<View> read(@PathVariable long taskId, @PathVariable String basisId) {
		return R.ok(service.read(taskId, basisId));
	}

	/** 车间现场核对整份批准的原实物并签收，保留本次首次动作号。 */
	@PostMapping(value = "/receive", consumes = "application/json")
	@PreAuthorize(INSPECTION + " and " + WORKSHOP)
	public R<View> receive(@PathVariable long taskId, @PathVariable String basisId, @RequestBody String raw) {
		return R.ok(service.receive(taskId, basisId, raw));
	}
	/** 车间按同一实际保管凭证退回整份原实物，保留原接件和退回动作号。 */
	@PostMapping(value = "/return", consumes = "application/json")
	@PreAuthorize(INSPECTION + " and " + WORKSHOP)
	public R<View> giveBack(@PathVariable long taskId, @PathVariable String basisId, @RequestBody String raw) {
		return R.ok(service.giveBack(taskId, basisId, raw));
	}

	/** 从同一已获批的实物依据回查实际判退库存过账。 */
	@GetMapping("/posting")
	@PreAuthorize(INSPECTION + " and (" + QUALITY + " or " + WORKSHOP + ")")
	public R<Posting> posting(@PathVariable long taskId, @PathVariable String basisId) {
		return R.ok(service.posting(taskId, basisId));
	}

	/** 车间按原批准和正式签发的实际接收原件登记判退库存。 */
	@PostMapping(value = "/posting", consumes = "application/json")
	@PreAuthorize(INSPECTION + " and " + WORKSHOP)
	public R<Posting> post(@PathVariable long taskId, @PathVariable String basisId, @RequestBody String raw) {
		return R.ok(service.post(taskId, basisId, raw));
	}
}
