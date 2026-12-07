package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.History;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Lookup;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Prepare;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Receipt;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Release;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.SupplyReconciliation;
import com.kitex.mom.mes.service.impl.MesPhysicalTransformHandoverService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 从实际在制库存追溯进入转换产出交仓。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesPhysicalTransform/warehouse-handover")
public class MesPhysicalTransformHandoverController {

	private final MesPhysicalTransformHandoverService service;

	/** 保存原号预约，同一原请求可核对已有回执。 */
	@Operation(summary = "预约在制转换产出交仓")
	@PreAuthorize("@pms.hasPermission('mes_physicalTransform_operate')")
	@PostMapping("/prepare")
	public R<Receipt> prepare(@RequestBody Prepare command) {
		return R.ok(service.prepare(command));
	}

	/** 沿实际库存核对仓库受理、作废及车间释放原件。 */
	@Operation(summary = "查看转换产出库存的交仓历史")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@GetMapping("/stock/{stockId}")
	public R<History> history(@PathVariable String stockId) {
		return R.ok(service.history(stockId));
	}

	/** 查询原投料、撤料过账及报工实耗的原凭证，须具备库存及投料查看权限。 */
	@Operation(summary = "核对转换放行库存的原供撤与实耗凭证")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_view') && @pms.hasPermission('mes_mesWarehouseFeed_view')")
	@GetMapping("/stock/{stockId}/supply-reconciliation")
	public R<SupplyReconciliation> supplyReconciliation(@PathVariable String stockId) {
		return R.ok(service.supplyReconciliation(stockId));
	}

	/** 超时、取消或已实收后按同一永久原号核对真实结果。 */
	@Operation(summary = "按原号核查转换产出交仓回执")
	@PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@GetMapping("/{requestId}")
	public R<Lookup> lookup(@PathVariable String requestId) {
		return R.ok(service.lookup(requestId));
	}

	/** 原申请人可撤回未收预约，或在原仓已关闭分收通知后解除占用。 */
	@Operation(summary = "释放尚未实收的转换产出预约")
	@PreAuthorize("@pms.hasPermission('mes_physicalTransform_operate')")
	@PostMapping("/{requestId}/release")
	public R<Receipt> release(@PathVariable String requestId, @RequestBody Release command) {
		return R.ok(service.release(requestId, command));
	}
}
