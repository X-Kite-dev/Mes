package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsBatchReworkDraftDTO.Command;
import com.kitex.mom.qms.dto.QmsBatchReworkDraftDTO.View;
import com.kitex.mom.qms.service.impl.QmsBatchReworkDraftService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 按实际工序检验和批量判退原件申请及回查正式 MES 返工草稿。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/task/{taskId}/batch-rework-basis/{basisId}/instruction/draft")
public class QmsBatchReworkDraftController {

	private static final String INSPECTION = "@pms.hasPermission('procedureTask:show')";
	private static final String QUALITY = "@pms.hasPermission('procedureTask:handle')";
	private static final String WORKSHOP = "@pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_edit')";

	private final QmsBatchReworkDraftService service;

	/** 查实际判退原件的草稿申请、后续原号和 MES 回执。 */
	@GetMapping
	@PreAuthorize(INSPECTION + " and (" + QUALITY + " or (" + WORKSHOP + "))")
	public R<View> read(@PathVariable long taskId, @PathVariable String basisId) {
		return R.ok(service.read(taskId, basisId));
	}

	/** 质检保留本次动作后从同一原号申请或恢复 MES 草稿。 */
	@PostMapping
	@PreAuthorize(INSPECTION + " and " + QUALITY)
	public R<View> request(@PathVariable long taskId, @PathVariable String basisId, @RequestBody Command command) {
		return R.ok(service.request(taskId, basisId, command));
	}
}
