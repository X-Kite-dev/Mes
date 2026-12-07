package com.kitex.mom.wms.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.wms.dto.WmsAllocationStockEvidenceDTO.Page;
import com.kitex.mom.wms.entity.WmsAllocationBillEntity;
import com.kitex.mom.wms.mapper.WmsAllocationBillMapper;
import com.kitex.mom.wms.mapper.WmsAllocationStockEvidenceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 普通跨仓调拨的本仓入账查询，严格沿原单与出入侧的岗位授权。 */
@Service
@RequiredArgsConstructor
public class WmsAllocationStockEvidenceService {

	private final WmsAllocationBillMapper bills;
	private final WmsAllocationStockEvidenceMapper evidence;
	private final WmsMobileWarehouseAccess access;
	private final PermissionService permissions;
	private final ObjectMapper json;

	/**
	 * 从同一只读快照核原单和本仓的实物入账凭证。
	 *
	 * @param billId 原调拨单主键，必须属于当前租户工厂及所选仓
	 * @param warehouse 实际来源仓或目的仓，必须持有对应侧权限
	 * @param afterFlowId 上一页最后一笔流水主键，首页可为空
	 * @return 本仓凭证分页，未安装查询结构时为空。原单或岗位权限不符会明确拒绝
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Page read(Long billId, String warehouse, Long afterFlowId) {
		if (billId == null || billId <= 0 || (afterFlowId != null && afterFlowId <= 0) || warehouse == null
				|| warehouse.isBlank() || warehouse.length() > 100 || !warehouse.equals(warehouse.strip())
				|| warehouse.contains("*") || warehouse.contains("?")) {
			throw new CheckedException("请选择实际调拨原单和仓库");
		}
		var scope = WmsAllocationMobileReceiptService.requireScope();
		access.requireFactory(false);
		var bill = bills.selectOne(Wrappers.<WmsAllocationBillEntity>lambdaQuery()
				.eq(WmsAllocationBillEntity::getId, billId)
				.eq(WmsAllocationBillEntity::getTenantId, scope.tenantId())
				.eq(WmsAllocationBillEntity::getFactoryCode, scope.factoryCode()));
		if (bill == null || bill.getBillNo() == null || bill.getBillNo().isBlank() || !canRead(bill, warehouse)) {
			throw new CheckedException("当前仓库没有该调拨原单的入账查看权限");
		}
		if (!evidence.installed()) {
			return null;
		}
		String payload = evidence.read(scope.tenantId(), scope.factoryCode(), warehouse, billId, afterFlowId);
		if (payload == null) {
			throw new CheckedException("未能核对本仓原调拨，请刷新原单");
		}
		try {
			var page = json.readValue(payload, Page.class);
			if (page == null || page.records() == null || !billId.toString().equals(page.billId())
					|| !bill.getBillNo().equals(page.billNo()) || !warehouse.equals(page.warehouseCode())) {
				throw new CheckedException("调拨入账凭证与所选原单或仓库不一致");
			}
			return page;
		} catch (JsonProcessingException exception) {
			throw new CheckedException("调拨入账凭证格式无法核对", exception);
		}
	}

	/** 两侧沿各自已存在的查看或办理权限读取，接收仓权限不能用于发出仓的退回凭证。 */
	private boolean canRead(WmsAllocationBillEntity bill, String warehouse) {
		var sides = readableSides(warehouse);
		return (warehouse.equals(bill.getOldWarehouseCode()) && sides.source())
				|| (warehouse.equals(bill.getNewWarehouseCode()) && sides.target());
	}

	/**
	 * 核对实名账号持有的本仓发出侧及接收侧权限，供从已核原件的其他追溯入口复用。
	 *
	 * @param warehouse 已核组织下的实际仓库编码
	 * @return 分侧岗位权限；调用方仍需核对实际工厂和原业务单的所属仓
	 */
	public ReadableSides readableSides(String warehouse) {
		if (warehouse == null || warehouse.isBlank() || !warehouse.equals(warehouse.strip())
				|| warehouse.contains("*") || warehouse.contains("?")) {
			return new ReadableSides(false, false);
		}
		boolean source = permissions.hasPermission(
				"wms_wmsAllocationBill_view", "wms_wmsAllocationBill_view_" + warehouse,
				"wms_wmsAllocationBill_cancel", "wms_wmsAllocationBill_cancel_" + warehouse,
				"wms_wmsAllocationBill_add", "wms_wmsAllocationBill_add_" + warehouse);
		boolean target = permissions.hasPermission(
				"wms_wmsAllocationReceive_view", "wms_wmsAllocationReceive_view_" + warehouse,
				"wms_wmsAllocationReceive_rec", "wms_wmsAllocationReceive_rec_" + warehouse);
		return new ReadableSides(source, target);
	}

	/** 发出侧和接收侧独立识别，防止用另一侧权限读本侧库存。 */
	public record ReadableSides(boolean source, boolean target) {
	}
}
