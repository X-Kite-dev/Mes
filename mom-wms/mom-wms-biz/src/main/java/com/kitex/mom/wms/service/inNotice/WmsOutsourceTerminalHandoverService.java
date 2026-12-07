package com.kitex.mom.wms.service.inNotice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Action;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Command;
import com.kitex.mom.wms.entity.WmsInBillDetailEntity;
import com.kitex.mom.wms.mapper.WmsOutsourceTerminalHandoverStore;
import com.kitex.mom.wms.mapper.WmsPhysicalTransformHandoverMapper;
import com.kitex.mom.wms.service.WmsIdentifierPolicyService;
import com.kitex.mom.wms.service.WmsMobileWarehouseAccess;
import com.kitex.mom.wms.service.WmsWarehouseBusinessGuard;
import com.kitex.mom.wms.service.WmsWarehousePlacementGuard.Placement;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs.Check;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.body;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.checkReceipt;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.checkRequest;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.code;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.decode;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.id;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.require;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverContract.translate;

/** 以成品实收权限办理委外末序原件入库及独立红冲。 */
@Service
@RequiredArgsConstructor
public class WmsOutsourceTerminalHandoverService {

	private static final String BILL = "in_bill_product";
	private static final String NOTICE = "in_notice_product";

	private final WmsOutsourceTerminalHandoverStore store;
	private final WmsPhysicalTransformHandoverMapper stockPosting;
	private final WmsMobileWarehouseAccess access;
	private final WmsWarehouseBusinessGuard warehouses;
	private final WmsIdentifierPolicyService identifiers;
	private final PermissionService permissions;
	private final WmsBillPermissionProofs proofs;
	private final ObjectMapper json;

	/** 分页查询实际已授权的目标仓及可办理动作。旧库显示尚未安装专用账。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ObjectNode desk(String warehouse, int page, int size) {
		var scope = scope(warehouse, false);
		var grants = grants(warehouse);
		require(grants.readable(), "当前账号没有该仓的成品实收查看权限");
		require(page >= 1 && size >= 1 && size <= 50, "每页允许查看 1 至 50 笔委外交仓");
		ObjectNode result;
		if (store.installed()) {
			result = decode(json, store.desk(scope.tenant(), scope.factory(), warehouse, page, size));
			require(result != null && warehouse.equals(result.path("warehouseCode").asText())
					&& result.path("handovers").isArray() && result.path("total").isIntegralNumber(),
					"未能核对该仓委外交仓清单，请稍后重试");
		}
		else {
			result = json.createObjectNode().put("warehouseCode", warehouse).put("available", false)
					.put("page", page).put("size", size).put("total", 0);
			result.putArray("sources");
			result.putArray("handovers");
		}
		boolean enabled = result.path("available").asBoolean();
		return result.put("canReceive", enabled && grants.receive()).put("canApplyReverse", enabled && grants.apply())
				.put("canReview", enabled && grants.review()).put("currentActorId", Long.toString(scope.actor()));
	}

	/** 当前仓授权岗位可查原动作，旧库位或仓配置变化不会重算已过账结果。 */
	@Transactional(readOnly = true)
	public ObjectNode receipt(String warehouse, String requestId) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前账号没有该仓的成品实收查看权限");
		checkRequest(requestId);
		checkInstalled();
		return original(scope, warehouse, requestId);
	}

	/** 权限按原接收仓逐次校验，实际库存过账和回执在同一数据库事务提交。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ObjectNode command(Command command, boolean mobile) {
		checkCommand(command);
		var warehouse = command.warehouseCode();
		var scope = scope(warehouse, true);
		var grants = grants(warehouse);
		boolean allowed = switch (command.action()) {
			case RECEIVE -> grants.receive();
			case APPLY_REVERSE, RETRACT_REVERSE -> grants.apply();
			case APPROVE_REVERSE, REJECT_REVERSE -> grants.review();
			default -> false;
		};
		require(allowed, "当前账号没有该仓相应的成品实收或红冲权限");
		checkInstalled();
		require(store.lockRequest(scope.tenant(), scope.factory(), command.requestId()), "原请求仍在办理，请保留原号后核对");
		if (command.action() == Action.RECEIVE && original(scope, warehouse, command.requestId()) == null) {
			checkPlacement(command, mobile);
			checkIdentifiers(scope, command);
		}
		try {
			var result = decode(json, store.command(scope.tenant(), scope.factory(), scope.account(), command.requestId(),
					body(json, command, scope.actor()).toString()));
			checkReceipt(result, command.requestId());
			require(warehouse.equals(result.path("warehouseCode").asText())
					&& command.handoverId().equals(result.path("handoverId").asText()),
					"仓库回证与本次交仓或目标仓不一致，请保留原号核对");
			return result;
		}
		catch (DataAccessException exception) {
			throw translate(exception);
		}
	}

	private void checkCommand(Command command) {
		require(command != null && command.action() != null && command.action() != Action.SUBMIT
				&& command.action() != Action.CANCEL && command.resultId() == null, "请从原交仓凭证选择仓库办理动作");
		checkRequest(command.requestId());
		code(command.warehouseCode(), 100, "实际接收仓");
		id(command.handoverId());
		if (command.operationCode() != null) {
			code(command.operationCode(), 100, "原委外工序任务号");
		}
		if (command.action() == Action.RECEIVE) {
			code(command.siteCode(), 100, "实际接收库位");
			code(command.scanCode(), 200, "原实物码或出库单号");
			if (command.containerCode() != null) {
				code(command.containerCode(), 100, "实际接收容器");
			}
			require(command.reason() == null, "按原实物和实际地点实收，无须填写红冲原因");
		}
		else {
			code(command.reason(), 300, "红冲办理原因");
			require(command.siteCode() == null && command.containerCode() == null && command.scanCode() == null,
					"红冲沿原实收凭证办理，请核对原库位和原件");
		}
	}

	private void checkPlacement(Command command, boolean mobile) {
		if (mobile) {
			warehouses.checkMobile(command.warehouseCode());
		}
		warehouses.check(command.warehouseCode(), "product", true);
		warehouses.checkPlacements(command.warehouseCode(), List.of(new Placement(command.siteCode(), command.containerCode())));
	}

	/** 复用成品入库的标识规则。只有原物料及实际条码能够参与校验。 */
	private void checkIdentifiers(Scope scope, Command command) {
		var row = decode(json, store.record(scope.tenant(), scope.factory(), command.warehouseCode(), id(command.handoverId())));
		require(row != null && command.handoverId().equals(row.path("handoverId").asText())
				&& command.warehouseCode().equals(row.path("warehouseCode").asText())
				&& command.scanCode().equals(row.path("scanCode").asText()), "实扫标识与本仓交仓原件不一致");
		String materialCode = code(row.path("materialCode").asText(), 100, "原实物物料");
		String unit = code(row.path("unit").asText(), 100, "原实物单位");
		String quantityText = row.path("quantity").asText();
		require(quantityText.matches("(0|[1-9][0-9]{0,19})(\\.[0-9]{1,8})?"), "原交仓数量不完整");
		BigDecimal quantity = new BigDecimal(quantityText);
		double compatible = quantity.doubleValue();
		require(quantity.signum() > 0 && Double.isFinite(compatible) && BigDecimal.valueOf(compatible).compareTo(quantity) == 0,
				"原交仓数量超出库存可以精确记账的范围");
		require(stockPosting.lockReceiptPolicy(), "仓库标识规则正在维护，请保留原号再试");
		var policy = identifiers.resolveEffective("product", materialCode);
		boolean serial = policy != null && Boolean.TRUE.equals(policy.getSerialManaged());
		require(row.path("serialManaged").isBoolean() && row.path("serialManaged").asBoolean() == serial,
				"当前成品标识策略与原交仓实物标识类型不一致，请核对物料策略");
		var line = new WmsInBillDetailEntity();
		line.setMatCode(materialCode);
		line.setMatUnit(unit);
		line.setMatNum(compatible);
		line.setMatBatch(row.path("batchNo").asText(null));
		line.setMatBarcode(row.path("materialBarcode").asText(null));
		identifiers.validateInbound("product", line);
	}

	private ObjectNode original(Scope scope, String warehouse, String requestId) {
		var result = decode(json, store.receipt(scope.tenant(), scope.factory(), warehouse, requestId));
		if (result != null) {
			checkReceipt(result, requestId);
			require(warehouse.equals(result.path("warehouseCode").asText()), "回证不是本仓原交仓，请重新核对");
		}
		return result;
	}

	/** 同时使用实际菜单授权和单据仓权限，支持既有菜单生成的仓级权限编码。 */
	private Grants grants(String warehouse) {
		var view = checks(BILL, "view", warehouse, "wms_bill_view_product", "wms_bill_view_in_product");
		var receive = checks(NOTICE, "inout", warehouse, "wms_notice_inout_product");
		var direct = checks(BILL, "add_review", warehouse, "wms_bill_add_review_product", "wms_bill_add_review_in_product");
		var review = checks(BILL, "review", warehouse, "wms_bill_review_product", "wms_bill_review_in_product");
		var add = checks(BILL, "add", warehouse, "wms_bill_add_product", "wms_bill_add_in_product");
		var edit = checks(BILL, "edit", warehouse, "wms_bill_edit_product", "wms_bill_edit_in_product");
		proofs.prefetch(Stream.of(view, receive, direct, review, add, edit).flatMap(List::stream).toList());
		boolean canReview = allowed(review);
		return new Grants(allowed(view) || allowed(receive), allowed(receive) && (canReview || allowed(direct)),
				allowed(add) || allowed(edit), canReview);
	}

	private List<Check> checks(String family, String action, String warehouse, String... names) {
		return Stream.of(names).flatMap(name -> Stream.of(name, name + "_" + warehouse))
				.filter(permissions::hasPermission)
				.map(permission -> new Check(family, action, warehouse, permission)).toList();
	}

	private boolean allowed(List<Check> checks) {
		return checks.stream().anyMatch(check -> proofs.hasProof(check.family(), check.action(), check.warehouseCode(), check.permission()));
	}

	private Scope scope(String warehouse, boolean write) {
		code(warehouse, 100, "实际接收仓");
		access.requireFactory(write);
		var actor = SecurityUtils.getUser();
		return new Scope(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(), actor.getId(),
				code(actor.getUsername(), 100, "实际办理账号"));
	}

	private void checkInstalled() {
		require(store.installed(), "当前工厂尚未部署委外末序成品实收和红冲");
	}

	/** 实际请求中的组织及实名人员。 */
	private record Scope(long tenant, String factory, long actor, String account) {
	}

	/** 当前原接收仓的岗位证明，动作权限在命令入口独立核验。 */
	private record Grants(boolean view, boolean receive, boolean apply, boolean review) {
		boolean readable() {
			return view || receive || apply || review;
		}
	}
}
