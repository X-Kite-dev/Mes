package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.enums.WarehouseTypeEnum;
import com.kitex.mom.mdm.feign.RemoteWarehouseService;
import com.kitex.mom.mes.mapper.MesOutsourceTerminalHandoverStore;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Action;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Command;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.body;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.checkReceipt;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.checkRequest;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.code;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.decode;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.id;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.require;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.translate;

/** 车间的委外末序交仓事务，沿原委外工序选取已确认的实物。 */
@Service
@RequiredArgsConstructor
public class MesOutsourceTerminalHandoverService {

	private final MesActualFactoryAccessService factories;
	private final PermissionService permissions;
	private final RemoteWarehouseService warehouses;
	private final MesOutsourceTerminalHandoverStore store;
	private final ObjectMapper json;

	/** 查询已授权工厂委外工序的交仓候选和凭证。旧版库显示本能力未安装。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ObjectNode desk(String operationCode) {
		code(operationCode, 100, "原委外工序任务号");
		var scope = scope(false);
		ObjectNode result;
		if (store.installed()) {
			result = decode(json, store.desk(scope.tenant(), scope.factory(), operationCode));
			require(result != null && operationCode.equals(result.path("operationCode").asText())
					&& result.path("sources").isArray() && result.path("handovers").isArray(),
					"未核对到当前委外工序的交仓账，请选择实际任务");
		}
		else {
			result = json.createObjectNode().put("operationCode", operationCode).put("available", false);
			result.putArray("sources");
			result.putArray("handovers");
		}
		boolean enabled = result.path("available").asBoolean() && canPrepare();
		return result.put("canSubmit", enabled).put("canCancel", enabled).put("currentActorId", Long.toString(scope.actor()));
	}

	/** 已受理或已取消的原动作只由实际办理账号在同一工序下恢复。 */
	@Transactional(readOnly = true)
	public ObjectNode receipt(String operationCode, String requestId) {
		code(operationCode, 100, "原委外工序任务号");
		checkRequest(requestId);
		var scope = scope(false);
		checkInstalled();
		return original(scope, operationCode, requestId);
	}

	/** 以整份委外实物提交或撤销交仓。实际入账由目标仓岗位办理。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ObjectNode command(Command command) {
		checkCommand(command);
		require(canPrepare(), "当前账号没有委外末序交仓办理权限");
		var scope = scope(true);
		checkInstalled();
		require(store.lockRequest(scope.tenant(), scope.factory(), command.requestId()), "原请求仍在办理，请保留原号后核对");
		if (command.action() == Action.SUBMIT && original(scope, command.operationCode(), command.requestId()) == null) {
			checkWarehouse(scope, command.warehouseCode());
		}
		try {
			var result = decode(json, store.command(scope.tenant(), scope.factory(), scope.account(), command.requestId(),
					body(json, command, scope.actor()).toString()));
			checkReceipt(result, command.requestId());
			require(command.operationCode().equals(result.path("operationCode").asText())
					&& command.warehouseCode().equals(result.path("warehouseCode").asText()),
					"交仓回证与本次工序或收货仓不一致，请保留原号核对");
			return result;
		}
		catch (DataAccessException exception) {
			throw translate(exception);
		}
	}

	private void checkCommand(Command command) {
		require(command != null && (command.action() == Action.SUBMIT || command.action() == Action.CANCEL),
				"请选择委外交仓或取消交仓");
		checkRequest(command.requestId());
		code(command.operationCode(), 100, "原委外工序任务号");
		code(command.warehouseCode(), 100, "实际收货仓");
		require(command.siteCode() == null && command.containerCode() == null && command.scanCode() == null,
				"实收库位、容器和扫描码由仓库岗位登记");
		if (command.action() == Action.SUBMIT) {
			id(command.resultId());
			require(command.handoverId() == null && command.reason() == null, "请从已确认的原委外实绩提交交仓");
		}
		else {
			id(command.handoverId());
			require(command.resultId() == null, "未收作废请从原交仓记录办理");
			code(command.reason(), 300, "取消交仓原因");
		}
	}

	private ObjectNode original(Scope scope, String operation, String request) {
		var result = decode(json, store.receipt(scope.tenant(), scope.factory(), scope.account(), request));
		if (result != null && operation.equals(result.path("operationCode").asText())) {
			return checkReceipt(result, request);
		}
		return null;
	}

	private void checkWarehouse(Scope scope, String warehouseCode) {
		var response = warehouses.getByCode(warehouseCode);
		var warehouse = response == null ? null : response.getData();
		require(response != null && response.isOk() && warehouse != null && Boolean.TRUE.equals(warehouse.getStatus())
				&& warehouseCode.equals(warehouse.getWarehouseCode()) && scope.factory().equals(warehouse.getFactoryCode())
				&& Long.valueOf(scope.tenant()).equals(warehouse.getTenantId()) && "0".equals(warehouse.getDelFlag())
				&& WarehouseTypeEnum.PRODUCT.getCode().equals(warehouse.getWarehouseType()),
				"请选择当前工厂已启用的成品仓");
	}

	private boolean canPrepare() {
		return permissions.hasPermission("mesTaskReport:report", "mesStationPass:report")
				&& permissions.hasPermission("mes_materialReceipt_receive");
	}

	private void checkInstalled() {
		require(store.installed(), "当前工厂尚未部署委外末序交仓账");
	}

	private Scope scope(boolean write) {
		String factory = factories.require(write ? "write" : "read");
		var user = SecurityUtils.getUser();
		return new Scope(TenantContextHolder.getTenantId(), factory, user.getId(), code(user.getUsername(), 100, "实际办理账号"));
	}

	/** 已验证的当前租户、工厂与实名人员。 */
	private record Scope(long tenant, String factory, long actor, String account) {
	}
}
