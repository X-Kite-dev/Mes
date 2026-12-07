package com.kitex.mom.wms.service.special;

import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Lookup;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Proof;
import com.kitex.mom.qms.feign.RemoteQmsOutsourceInspection;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Delivery;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionProgress;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Order;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Reconciliation;
import com.kitex.mom.wms.service.special.WmsSpecialAccess.Actor;
import com.kitex.mom.wms.service.special.WmsSpecialAccess.Scope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.field;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.id;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.quantity;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.require;

/** 精确提供原回货库存的检验来源，并把 QMS 终判回读到同一实收流水。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WmsOutsourceInspectionService {

	private static final int MAX_SOURCE_LINES = 200;
	private static final InspectionProgress UNAVAILABLE = new InspectionProgress("UNAVAILABLE", null, null);

	private final WmsSpecialRepository repository;
	private final WmsSpecialAccess access;
	private final RemoteQmsOutsourceInspection quality;

	/**
	 * @param flowId 选中的原实收流水主键
	 * @return 属于当前工厂及授权原仓的唯一隔离库存来源
	 */
	public InspectionSource source(String flowId) {
		long receipt = id(flowId);
		var actor = sourceActor();
		var rows = repository.inspectableOutsourceSources(actor.tenant(), actor.factory(), receipt, null);
		require(rows.size() == 1 && access.allowed(actor.atWarehouse(rows.get(0).warehouseCode()), "view"),
				"当前工厂及授权仓库未找到完整的委外回货原件");
		return rows.get(0);
	}

	/**
	 * @param billNo 实际收货单号
	 * @return 本厂本仓有权查询且库存原件完整的实际回货明细
	 */
	public List<InspectionSource> sources(String billNo) {
		field(billNo, 100, true, "原收货单号");
		var actor = sourceActor();
		var visible = repository.inspectableOutsourceSources(actor.tenant(), actor.factory(), null, billNo);
		require(visible.size() <= MAX_SOURCE_LINES, "同号实收来源超过原单明细上限，请核对实际入库单");
		return visible.stream().filter(row -> access.allowed(actor.atWarehouse(row.warehouseCode()), "view")).toList();
	}

	private Actor sourceActor() {
		var actor = access.actor();
		WmsSpecialAccess.requireMesOutsourceUser(actor.userId());
		require(access.factoryAllowed(actor, false), "未获得实际工厂的收货查询权限");
		require(repository.outsourceInspectionReady(), "外协回货检验尚未启用，请核对V4第517节");
		return actor;
	}

	/**
	 * 原仓核账事务提交后再查询 QMS，避免与 QMS 登记时回读 WMS 形成互相等待。
	 * 远端失败只影响质检进度，已核实的物流和数量仍可使用。
	 *
	 * @param reconciliation 已按实际工厂和所有原仓核过权限的物流账
	 * @return 保持原账数据并逐笔附上当前检验状态
	 */
	public Reconciliation withResults(Reconciliation reconciliation) {
		if (!"FOUND".equals(reconciliation.status())
				|| reconciliation.orders().stream().flatMap(order -> order.deliveries().stream())
						.noneMatch(WmsOutsourceInspectionService::requiresLookup)) {
			return reconciliation;
		}
		var actor = access.actor();
		boolean ready = qualityDirectoryReady(actor);
		var orders = reconciliation.orders().stream().map(order -> withResults(actor, order, ready)).toList();
		return new Reconciliation(reconciliation.status(), orders);
	}

	private boolean qualityDirectoryReady(Actor actor) {
		try {
			return repository.outsourceInspectionReady();
		}
		catch (RuntimeException exception) {
			log.warn("委外回货检验目录未核定，工厂={}，异常={}", actor.factory(), exception.getClass().getSimpleName());
			return false;
		}
	}

	private Order withResults(Actor actor, Order order, boolean ready) {
		var inspections = new HashMap<String, InspectionProgress>();
		var targets = order.deliveries().stream().filter(WmsOutsourceInspectionService::requiresLookup).toList();
		for (int offset = 0; offset < targets.size(); offset += MAX_SOURCE_LINES) {
			var batch = targets.subList(offset, Math.min(offset + MAX_SOURCE_LINES, targets.size()));
			try {
				require(ready, "委外原件保护尚未就绪");
				inspections.putAll(results(actor, order, batch));
			}
			catch (RuntimeException exception) {
				log.warn("委外回货质检未核定，工厂={}，申请={}，异常={}", actor.factory(), order.orderId(),
						exception.getClass().getSimpleName());
				for (var delivery : batch) {
					inspections.put(delivery.flowId(), UNAVAILABLE);
				}
			}
		}
		var deliveries = order.deliveries().stream().map(delivery -> inspections.containsKey(delivery.flowId())
				? delivery.withInspection(inspections.get(delivery.flowId())) : delivery).toList();
		return new Order(order.orderId(), order.warehouseCode(), order.partyCode(), order.state(), order.reference(),
				order.plannedOutput(), order.received(), order.outputReturned(), order.netOutput(), order.declaredShortfall(),
				order.pendingOutput(), order.closureReference(), order.issues(), deliveries, order.outputUnit());
	}

	private Map<String, InspectionProgress> results(Actor actor, Order order, List<Delivery> batch) {
		var expected = new HashMap<String, Delivery>();
		for (var delivery : batch) {
			expected.put(delivery.flowId(), delivery);
		}
		var result = new HashMap<String, InspectionProgress>();
		for (var proof : readProofs(order.warehouseCode(), batch.stream().map(Delivery::flowId).toList())) {
			var delivery = proof == null ? null : expected.get(proof.flowId());
			require(delivery != null, "QMS检验回执与所选原实收不一致");
			var progress = verifyResult(actor.tenant(), actor.factory(), order.warehouseCode(), order.orderId(),
					delivery.stockId(), delivery.unit(), delivery.received(), proof);
			require(result.putIfAbsent(delivery.flowId(), progress) == null, "同一原收货返回了重复检验结果");
		}
		// 成功响应中缺少这条原收货才表示尚未登记。远端拒绝或回执矛盾由调用方显示未知。
		return result;
	}

	/**
	 * 按受保护原件核对 QMS 登记或签发。仓库使用原操作人令牌回查真实判定，
	 * 允许清单显示核定失败，办理和关闭遇到核定失败时拒绝提交。
	 *
	 * @param scope 已核工厂及原仓权限的实际人员
	 * @param sources 仍可读取的原入库证据，包含已完成出库的历史原件
	 * @return 原流水及其实际检验进展。成功响应中缺少原件表示尚未登记
	 */
	Map<String, InspectionProgress> protectedProgress(Scope scope, List<InspectionSource> sources) {
		var result = new HashMap<String, InspectionProgress>();
		for (int offset = 0; offset < sources.size(); offset += MAX_SOURCE_LINES) {
			var batch = sources.subList(offset, Math.min(offset + MAX_SOURCE_LINES, sources.size()));
			var expected = batch.stream().collect(Collectors.toMap(InspectionSource::flowId, Function.identity()));
			for (var proof : readProofs(scope.warehouse(), batch.stream().map(InspectionSource::flowId).toList())) {
				var source = proof == null ? null : expected.get(proof.flowId());
				require(source != null, "QMS检验回执与所选原实收不一致");
				var progress = verifyResult(scope.tenant(), scope.factory(), scope.warehouse(), source.orderId(),
						source.stockId(), source.unit(), source.quantity(), proof);
				require(result.putIfAbsent(source.flowId(), progress) == null, "同一原收货返回了重复检验结果");
			}
		}
		return result;
	}

	private List<Proof> readProofs(String warehouse, List<String> flows) {
		var response = quality.proofs(new Lookup(warehouse, flows));
		require(response != null && response.isOk() && response.getData() != null
						&& response.getData().size() <= flows.size(),
				"QMS回货检验结果缺失");
		return response.getData();
	}

	private InspectionProgress verifyResult(Long tenant, String factory, String warehouse, String orderId,
			String stockId, String unit, String received, Proof proof) {
		id(proof.taskId());
		require(tenant.toString().equals(proof.tenantId()) && factory.equals(proof.factoryCode())
						&& warehouse.equals(proof.warehouseCode()) && orderId.equals(proof.orderId())
						&& stockId.equals(proof.stockId()) && unit.equals(proof.unit())
						&& quantity(received).compareTo(quantity(proof.quantity())) == 0,
				"QMS检验回执的实际组织、原件、数量或单位不一致");
		boolean inspecting = "INSPECTING".equals(proof.status()) && proof.decidedAt() == null;
		boolean decided = ("QUALIFIED".equals(proof.status()) || "REJECTED".equals(proof.status()))
				&& proof.decidedAt() != null && !proof.decidedAt().isBlank();
		require(inspecting || decided, "QMS检验状态与判定凭证不符");
		return new InspectionProgress(proof.status(), proof.taskId(), proof.decidedAt());
	}

	private static boolean requiresLookup(Delivery delivery) {
		return delivery.inspection() != null && "WAITING_INSPECTION".equals(delivery.inspection().status());
	}
}
