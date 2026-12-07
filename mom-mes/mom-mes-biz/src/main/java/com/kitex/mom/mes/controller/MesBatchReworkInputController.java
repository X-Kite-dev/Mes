package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.View;
import com.kitex.mom.mes.service.impl.MesBatchReworkInputService;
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

/** 在正式批返工工单核对实际判退库存，并办理该工单的实物接收和退回。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/{id}/batch-rework-input")
public class MesBatchReworkInputController {

	private static final String WORK_ORDER = "@pms.hasPermission('mesTask:show')";
	private static final String WORKSHOP = "@pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mes_mesWarehouseLiveStock_edit')";

	private final MesBatchReworkInputService service;

	/** 查询本厂这张返工工单的原件和当前交接事实，传原动作号时回查该次永久回执。 */
	@Operation(summary = "查询原返工工单的实物交接")
	@GetMapping
	@PreAuthorize(WORK_ORDER)
	public R<View> read(@PathVariable long id, @RequestParam(required = false) String actionId) {
		return R.ok(service.read(id, actionId));
	}

	/** 现场经办人按工单原件点收或退回，重复动作回读首次实际回执。 */
	@Operation(summary = "按原件接收或退回批返工实物")
	@PostMapping(consumes = "application/json")
	@PreAuthorize(WORK_ORDER + " and " + WORKSHOP)
	public R<View> move(@PathVariable long id, @RequestBody String raw) {
		return R.ok(service.move(id, raw));
	}
}
