package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesRouteMoldCavityDTO.Edit;
import com.kitex.mom.mes.dto.MesRouteMoldCavityDTO.State;
import com.kitex.mom.mes.service.impl.MesRouteMoldCavityService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 原路线工艺维护人员按真实模具绑定查看和编辑工程草案布局。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesProcessProcedureMold/bindings/{bindingId}/cavities")
public class MesRouteMoldCavityController {

	private final MesRouteMoldCavityService service;

	/** @param bindingId 当前工厂选定的原模具绑定 */
	@GetMapping
	@Operation(summary = "读取工序模具穴位布局")
	@PreAuthorize("@pms.hasPermission('mdm_mdmProcessRoute_view')")
	public R<State> read(@PathVariable String bindingId) {
		return R.ok(service.read(bindingId));
	}

	/** 保存本次原绑定的布局及启用状态，正式版本沿原工程发布。 */
	@PutMapping
	@Operation(summary = "维护真实模具绑定的穴位布局")
	@PreAuthorize("@pms.hasPermission('mdm_mdmProcessRoute_edit')")
	public R<State> save(@PathVariable String bindingId, @RequestBody Edit edit) {
		return R.ok(service.save(bindingId, edit));
	}
}
