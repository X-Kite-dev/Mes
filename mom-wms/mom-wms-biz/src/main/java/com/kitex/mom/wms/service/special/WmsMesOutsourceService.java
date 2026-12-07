package com.kitex.mom.wms.service.special;

import com.kitex.mom.mdm.entity.MdmSupplierEntity;
import com.kitex.mom.mdm.feign.RemoteSupplierService;
import com.kitex.mom.wms.api.feign.RemoteMesOutsourceAuthority;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Delivery;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionProgress;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Issue;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Order;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Action;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Balance;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Command;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Direction;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Flow;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Kind;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Line;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.OrderDocument;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Plan;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Receipt;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.View;
import com.kitex.mom.wms.service.special.WmsSpecialAccess.Scope;
import com.kitex.mom.wms.service.special.WmsSpecialRepository.MesOutsourceLink;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.checkClosure;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.field;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.id;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.number;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.quantity;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.require;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.text;

/**
 * 确认正式委外建单依据，并从已验真的特殊收发凭据投影发料在外量、加工品交付与关闭处置。
 */
@Service
@RequiredArgsConstructor
public class WmsMesOutsourceService {
	private static final String REFERENCE_PREFIX = "MES-OUTSOURCE:";

	private final WmsSpecialRepository repository;
	private final RemoteMesOutsourceAuthority authority;
	private final RemoteSupplierService suppliers;
	private final WmsOutsourceMoveService custody;

	/** 新关闭先核加工品的原件签发和应退实物；已关闭历史沿原关闭凭证读取。 */
	void requireClosable(Scope scope, OrderDocument order, List<Flow> flows) {
		custody.requireClosable(scope, order, flows);
	}

	/**
	 * 有保留前缀的新申请须沿实际工序验证来源，随后跨仓核对是否已建有效申请。
	 *
	 * @param scope 已有工厂写权限和原仓申请权限的办理人
	 * @param plan  已按当前 MDM 主档冻结基本单位的原生 WMS 计划
	 * @return 原 MES 下达依据。普通申请返回空值
	 */
	Source confirmCreate(Scope scope, Plan plan) {
		String reference = text(plan.reference());
		if (!reference.startsWith(REFERENCE_PREFIX)) {
			return null;
		}
		WmsSpecialAccess.requireMesOutsourceUser(scope.userId());
		String operationId = reference.substring(REFERENCE_PREFIX.length());
		long operation = id(operationId);
		var output = output(plan, operation);
		require(repository.mesOutsourceReady(), "MES委外来源尚未就绪，请核对V4第516节");
		var response = authority.read(operationId, scope.warehouse());
		require(response != null && response.isOk() && response.getData() != null,
				"MES未能确认原委外工序，请核对实际来源及人员权限");
		var source = response.getData();
		require(scope.tenant().toString().equals(source.tenantId()) && scope.factory().equals(source.factoryCode())
						&& operationId.equals(source.operationId()) && reference.equals(source.reference()),
				"MES委外依据与实际工序或组织不一致");
		id(source.taskId());
		id(source.apsOperationId());
		field(source.operationCode(), 100, true, "MES工序任务号");
		field(source.taskCode(), 100, true, "MES生产工单号");
		field(source.routeNodeCode(), 64, true, "MES稳定路线节点");
		require(output.materialCode().equals(source.materialCode()) && output.unit().equals(source.unit())
						&& quantity(output.quantity()).compareTo(quantity(source.quantity())) == 0,
				"委外加工品、基本单位或计划总量与MES原工序不一致");
		confirmSupplier(scope, plan.partyCode());
		// 先持有原仓锁再竞争跨仓工序锁。来源、原申请和建单回执由本地事务一并提交。
		repository.lockMesOutsource(scope.tenant(), scope.factory(), operation);
		require(!repository.hasActiveMesOutsource(scope, operation), "该MES工序已有有效的外协申请，请核对原单");
		return source;
	}

	/** 按实际组织和编号确认唯一启用的加工方主档。历史回读保留申请原快照。 */
	private void confirmSupplier(Scope scope, String partyCode) {
		var query = new MdmSupplierEntity();
		query.setTenantId(scope.tenant());
		query.setFactoryCode(scope.factory());
		query.setSupplierCode(partyCode);
		query.setStatus(true);
		var response = suppliers.getList(query);
		require(response != null && response.isOk() && response.getData() != null,
				"加工方供应商主档核验失败");
		var rows = response.getData();
		require(rows.size() == 1, "加工方须为当前工厂唯一且启用的供应商");
		var supplier = rows.get(0);
		require(supplier != null && scope.tenant().equals(supplier.getTenantId())
						&& scope.factory().equals(supplier.getFactoryCode()) && partyCode.equals(supplier.getSupplierCode())
						&& Boolean.TRUE.equals(supplier.getStatus()), "加工方供应商已停用或组织不一致");
	}

	/**
	 * 用同一原仓事务内已核实的 WMS 原申请和凭据计算可供 MES 对账的数量。
	 *
	 * @param scope 已核权限且持有原仓事务锁的实际组织
	 * @param operationId 原 MES 工序主键
	 * @param link 正式冻结的 WMS 来源关联
	 * @param view 原生收发详情，已沿正式单据验明全部实物流水
	 * @return 原单状态及逐流水余额，发料和交付分别沿各自基本单位计算
	 */
	Order reconcileOrder(Scope scope, long operationId, MesOutsourceLink link, View view) {
		var order = view.order();
		var output = output(order.plan(), operationId);
		require(order.id().equals(link.orderId()) && order.warehouseCode().equals(link.warehouseCode())
						&& output.materialCode().equals(link.materialCode()) && output.unit().equals(link.unit())
						&& quantity(output.quantity()).compareTo(link.plannedQuantity()) == 0,
				"MES委外绑定与WMS冻结申请不一致");
		var outputBalance = view.balances().stream().filter(Balance::output).findFirst()
				.orElseThrow(() -> new IllegalStateException("WMS委外原单缺少加工品交付余额"));
		var registered = view.operations().stream().filter(r -> "REGISTERED".equals(r.status())).toList();
		var flows = registered.stream().flatMap(r -> r.flows().stream()).toList();
		var closure = closure(scope, view, registered, flows);

		var returns = new HashMap<String, BigDecimal>();
		for (var flow : flows) {
			if (flow.sourceFlowId() != null) {
				returns.merge(flow.sourceFlowId(), quantity(flow.quantity()), BigDecimal::add);
			}
		}
		var accounted = new HashMap<String, BigDecimal>();
		var shortfall = BigDecimal.ZERO;
		if (closure != null) {
			for (var declaration : closure.closeLines()) {
				if (declaration.sourceFlowId() == null) {
					shortfall = quantity(declaration.quantity());
				} else {
					accounted.put(declaration.sourceFlowId(), quantity(declaration.quantity()));
				}
			}
		}
		var issues = new ArrayList<Issue>();
		var deliveries = new ArrayList<Delivery>();
		for (var receipt : registered) {
			for (var flow : receipt.flows()) {
				if (flow.sourceFlowId() != null) {
					require(receipt.action() == Action.RETURN, "原退回流水与办理动作不一致");
					continue;
				}
				var returned = returns.getOrDefault(flow.id(), BigDecimal.ZERO);
				var net = quantity(flow.quantity()).subtract(returned);
				var identity = flow.identity();
				if (output.lineId().equals(flow.lineId())) {
					require(receipt.action() == Action.RECEIVE_OUTPUT, "原交付入库流水与办理动作不一致");
					// 已登记物流凭据保持原样。只有已隔离的正式加工品才拥有独立的检验状态。
					var inspection = WmsSpecialExecutionContext.OUTSOURCE_OUTPUT.equals(identity.get("qualitySourceType"))
							? new InspectionProgress("WAITING_INSPECTION", null, null)
							: new InspectionProgress("LEGACY", null, null);
					deliveries.add(new Delivery(flow.id(), receipt.billNo(), flow.stockId(),
							identity.get("matBarcode"), identity.get("matBatch"), output.materialCode(), output.unit(),
							flow.quantity(), number(returned), number(net), inspection));
				} else {
					require(receipt.action() == Action.EXECUTE, "原发料出库流水与办理动作不一致");
					var disposed = accounted.getOrDefault(flow.id(), BigDecimal.ZERO);
					issues.add(new Issue(flow.id(), receipt.billNo(), identity.get("matCode"), identity.get("matUnit"),
							flow.quantity(), number(returned), number(disposed), number(net.subtract(disposed))));
				}
			}
		}
		var pending = new BigDecimal(outputBalance.remaining()).subtract(shortfall);
		return new Order(order.id(), order.warehouseCode(), order.plan().partyCode(), order.state(),
				order.plan().reference(), outputBalance.planned(), outputBalance.executed(), outputBalance.returned(),
				outputBalance.net(), number(shortfall), number(pending),
				closure == null ? null : closure.evidenceReference(), List.copyOf(issues), List.copyOf(deliveries),
				output.unit());
	}

	/** 关闭声明须有同版永久原命令，并与目前已证实的原发料和原交付余额逐项守恒。 */
	private Command closure(Scope scope, View view, List<Receipt> receipts, List<Flow> flows) {
		var closures = receipts.stream().filter(receipt -> receipt.action() == Action.CLOSE).toList();
		var order = view.order();
		boolean closed = "CLOSED".equals(order.state());
		require(closures.size() == (closed ? 1 : 0), "外协原单关闭状态与永久凭据不一致");
		if (!closed) {
			return null;
		}
		var receipt = closures.get(0);
		var command = receipt.original();
		require(Objects.equals(receipt.orderVersion(), order.version()) && order.id().equals(command.orderId())
						&& id(command.expectedVersion()) == id(order.version()) - 1 && command.plan() == null
						&& command.lines() != null && command.lines().isEmpty()
						&& repository.matchesMesOutsourceClosure(scope, receipt), "外协关闭原凭据与申请版本不一致");
		field(command.evidenceReference(), 200, true, "外协关闭对账凭证");
		checkClosure(order.plan(), flows, command.closeLines());
		return command;
	}

	/** 正式委外须按一个冻结加工品交付量核对原工序。 */
	private Line output(Plan plan, long operationId) {
		require(plan.kind() == Kind.OUTSOURCE && plan.direction() == Direction.OUT && plan.outputs().size() == 1
						&& (REFERENCE_PREFIX + operationId).equals(plan.reference()),
				"MES委外来源只适用于外协出库申请，且须填写唯一加工品交付计划");
		field(plan.partyCode(), 100, true, "加工方供应商");
		return plan.outputs().get(0);
	}
}
