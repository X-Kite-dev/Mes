package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Lookup;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Proof;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Register;
import com.kitex.mom.qms.service.impl.QmsOutsourceInspectionService;
import com.kitex.mom.qms.service.impl.QmsOutsourceInspectionService.TaskView;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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

/** 正式委外实收的报检入口及逐笔质量凭证。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/purchase/outsource")
@Tag(name = "委外实收来料检验")
public class QmsOutsourceInspectionController {

	private final QmsOutsourceInspectionService service;

	/** 按已过账原入库单查当前人员可报检的实收流水。 */
	@GetMapping("/candidates")
	@PreAuthorize("@pms.hasPermission('purchaseTask:add')")
	@Operation(summary = "查询委外实收报检原件")
	public R<List<InspectionSource>> candidates(@RequestParam("billNo") String billNo) {
		return R.ok(service.candidates(billNo));
	}

	/** 按同一实际收货流水幂等登记原生来料检验。 */
	@PostMapping("/register")
	@PreAuthorize("@pms.hasPermission('purchaseTask:add')")
	@Operation(summary = "登记委外实收质检")
	public R<Proof> register(@RequestBody Register request) {
		return R.ok(service.register(request));
	}

	/** 从原来料任务读取实际实收凭证，普通采购任务无委外来源。 */
	@GetMapping("/task/{taskId}")
	@PreAuthorize("@pms.hasPermission('purchaseTask:show')")
	@Operation(summary = "查询原来料任务的委外实收事实")
	public R<TaskView> task(@PathVariable("taskId") String taskId) {
		return R.ok(service.task(taskId));
	}

	/** 原仓权限和当前实际工厂由服务核验，供同一实名身份的委外业务回读。 */
	@PostMapping("/proofs")
	@Operation(summary = "批量回读委外实收检验凭证")
	public R<List<Proof>> proofs(@RequestBody Lookup lookup) {
		return R.ok(service.proofs(lookup));
	}
}
