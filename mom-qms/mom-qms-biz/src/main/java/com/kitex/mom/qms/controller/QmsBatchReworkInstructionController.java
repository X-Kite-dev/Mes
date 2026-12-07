package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.Action;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.Change;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.Policy;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.View;
import com.kitex.mom.qms.service.impl.QmsBatchReworkInstructionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 工厂批量返工审批设置及原实物签发与回查入口。 */
@RestController
@RequiredArgsConstructor
public class QmsBatchReworkInstructionController {

	private static final String POLICY = "/standard/batch-rework-approval";
	private static final String INSTRUCTION = "/inspection/procedure/task/{taskId}/batch-rework-basis/{basisId}/instruction";
	private static final String SHOW = "@pms.hasPermission('procedureTask:show')";
	private static final String QUALITY = "@pms.hasPermission('procedureTask:handle')";
	private static final String WORKSHOP = "@pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_edit')";

	private final QmsBatchReworkInstructionService service;

	/** 查询实际工厂明确设置的批量返工审批方式。 */
	@GetMapping(POLICY)
	@PreAuthorize("@pms.hasPermission('standard:show') or @pms.hasPermission('standard:edit')")
	public R<List<Policy>> policies() {
		return R.ok(service.policies());
	}

	/** 质量标准维护人员在现行配置版本上明确启停批量直批。 */
	@PutMapping(POLICY)
	@PreAuthorize("@pms.hasPermission('standard:edit')")
	public R<Policy> save(@RequestBody Change command) {
		return R.ok(service.save(command));
	}

	/** 在原批量依据下核对审批状态、签发或库存过账回执。 */
	@GetMapping(INSTRUCTION)
	@PreAuthorize(SHOW + " and (" + QUALITY + " or (" + WORKSHOP + "))")
	public R<View> instruction(@PathVariable long taskId, @PathVariable String basisId) {
		return R.ok(service.read(taskId, basisId));
	}

	/** 质量处置岗按已接收的原件和实际工序规则签发。 */
	@PostMapping(INSTRUCTION + "/sign")
	@PreAuthorize(SHOW + " and " + QUALITY)
	public R<View> sign(@PathVariable long taskId, @PathVariable String basisId, @RequestBody Action command) {
		return R.ok(service.sign(taskId, basisId, command));
	}

	/** 质量处置岗按原号撤签尚未过账的批量返工指令。 */
	@PostMapping(INSTRUCTION + "/revoke")
	@PreAuthorize(SHOW + " and " + QUALITY)
	public R<View> revoke(@PathVariable long taskId, @PathVariable String basisId, @RequestBody Action command) {
		return R.ok(service.revoke(taskId, basisId, command));
	}
}
