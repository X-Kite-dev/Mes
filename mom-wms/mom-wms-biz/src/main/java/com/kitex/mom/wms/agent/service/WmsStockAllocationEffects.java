package com.kitex.mom.wms.agent.service;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.wms.agent.mapper.WmsStockNonQualityEffectsMapper;
import com.kitex.mom.wms.agent.mapper.WmsStockNonQualityEffectsMapper.AllocationFlow;
import com.kitex.mom.wms.agent.mapper.WmsStockNonQualityEffectsMapper.AllocationReceipt;
import com.kitex.mom.wms.agent.mapper.WmsStockNonQualityEffectsMapper.ReceiptLookup;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Availability;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Query;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Result;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Side;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Target;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Transfer;
import com.kitex.mom.wms.agent.service.WmsAgentFactoryAccessService.Scope;
import com.kitex.mom.wms.service.overreturn.WmsOverReturnAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.amount;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.beforeObservation;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.effectTiming;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.id;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.inWindow;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.positive;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.sameMaterial;
import static com.kitex.mom.wms.agent.service.WmsStockNonQualityEffectService.warehouseCode;

/** 沿普通调拨的实际扣库与逐份收退凭证，复核对调查原行的影响及已授权的去向。 */
@Component
@RequiredArgsConstructor
class WmsStockAllocationEffects {

	private static final int MAX_FLOWS = 100;
	private static final int MAX_RECEIPTS = 200;
	private static final Set<String> RETURN_ACTIONS = Set.of("CANCEL_RETURN", "OVER_RETURN");
	private static final Set<String> RECEIPT_ACTIONS = Set.of("RECEIVE", "OVER_ACCEPT", "CANCEL_RETURN", "OVER_RETURN");
	private static final Set<String> DISCREPANCIES = Set.of("DISCREPANCY_PENDING", "DISCREPANCY_RESOLVED",
			"RETURN_EXCEPTION_PENDING", "RETURN_EXCEPTION_CLOSED");
	private static final Set<String> IN_FLIGHT = Set.of("IN_TRANSIT", "PARTIALLY_RECEIVED");
	private static final Set<String> TERMINAL = Set.of("RECEIVED", "PARTIALLY_CANCELLED", "CANCELLED");

	private final WmsStockNonQualityEffectsMapper mapper;
	private final WmsOverReturnAccess access;

	/** 读取范围和逐份实际证据。空列表只代表本次范围内未取得精确流水。 */
	record Transfers(Availability availability, List<Transfer> rows) {
	}

	/** 已核实的入账实物及可累计的同侧总量，读取不全时总量为空。 */
	private record Settlement(List<Target> targets, BigDecimal quantity) {
	}

	/** 用来保留单据在同侧存在未绑原发出流水的历史入账。 */
	private record BillWarehouse(Long billId, String warehouse) {
	}

	/**
	 * 原仓权限先于流水读取。按原单确定对应的实际接收仓，并在读取该仓逐份收退前单独验权。
	 * 已证实的原扣库与实收/返还始终分账；在途、审批或其他库存行的当前数量不改变原扣库量。
	 */
	Transfers read(Scope scope, Query query, LocalDateTime since, LocalDateTime checkedAt, Set<String> issues) {
		String warehouse = query.warehouseCode();
		boolean outbound = !readable(Set.of(warehouse), false, issues).isEmpty();
		boolean inbound = !readable(Set.of(warehouse), true, issues).isEmpty();
		if (!outbound && !inbound) {
			issues.add("本仓调拨发出或接收凭证需要相应的实际仓权限");
			return new Transfers(Availability.UNAVAILABLE, List.of());
		}
		if (!mapper.canReadAllocationReceipts()) {
			issues.add("正式调拨入账凭证当前不可读，请核对第475节及数据库读取权限");
			return new Transfers(Availability.UNAVAILABLE, List.of());
		}

		var flows = mapper.allocationFlows(scope, query, outbound, inbound, since, MAX_FLOWS + 1);
		boolean complete = flows.size() <= MAX_FLOWS;
		if (!complete) {
			issues.add("原库存调拨流水超过单次核对范围，请沿原单分段核对");
			flows = flows.subList(0, MAX_FLOWS);
		}
		var destinations = flows.stream().filter(flow -> issued(query, flow, checkedAt))
				.map(AllocationFlow::targetWarehouse).collect(Collectors.toSet());
		var authorized = readable(destinations, true, issues);
		var lookups = receiptLookups(query, flows, checkedAt, authorized);
		var receipts = lookups.isEmpty() ? List.<AllocationReceipt>of()
				: mapper.allocationReceipts(scope, List.copyOf(lookups), MAX_RECEIPTS + 1);
		boolean completeReceipts = receipts.size() <= MAX_RECEIPTS;
		if (!completeReceipts) {
			issues.add("调拨收退流水超过单次核对范围，请沿原单分段核对");
			receipts = receipts.subList(0, MAX_RECEIPTS);
		}
		Map<Long, AllocationReceipt> byId = receipts.stream()
				.collect(Collectors.toMap(AllocationReceipt::flowId, Function.identity()));
		Map<Long, List<AllocationReceipt>> bySource = receipts.stream().filter(row -> row.sourceFlowId() != null)
				.collect(Collectors.groupingBy(AllocationReceipt::sourceFlowId));
		Set<BillWarehouse> unlinked = receipts.stream().filter(row -> row.sourceFlowId() == null)
				.map(row -> new BillWarehouse(row.billId(), row.warehouse())).collect(Collectors.toSet());
		Set<Long> billsWithUnclearReceiptLinks = receipts.stream()
				.filter(row -> row.sourceFlowId() == null && !beforeObservation(row.occurredAt(), query))
				.map(AllocationReceipt::billId).collect(Collectors.toSet());
		List<Transfer> rows = new ArrayList<>();
		for (var flow : flows) {
			if ("out".equals(flow.direction())) {
				var linked = bySource.getOrDefault(flow.flowId(), List.of());
				// 旧发出只随已关联的调查后收退展示。无原流水键或落在取证时间边界的回执使本次取证待核。
				if (beforeObservation(flow.occurredAt(), query) && linked.stream()
						.noneMatch(receipt -> inWindow(receipt.occurredAt(), query, checkedAt))) {
					if (billsWithUnclearReceiptLinks.contains(flow.billId())
							|| linked.stream().anyMatch(receipt -> !beforeObservation(receipt.occurredAt(), query))) {
						issues.add("部分原调拨的后续收退关联或过账时点待核");
						complete = false;
					}
					if (issued(query, flow, checkedAt) && !authorized.contains(flow.targetWarehouse())) {
						issues.add("部分原仓调拨的后续收货需要实际接收仓权限");
						complete = false;
					}
					continue;
				}
				rows.add(outbound(query, flow, checkedAt, linked, unlinked, authorized, completeReceipts, issues));
			} else {
				var posting = inbound(query, flow, checkedAt, byId.get(flow.flowId()));
				if (posting.status() != Result.PENDING || !beforeObservation(flow.occurredAt(), query)) {
					rows.add(posting);
				}
			}
		}

		if (rows.stream().anyMatch(row -> row.status() == Result.PENDING || row.status() == Result.DISCREPANCY)) {
			issues.add("部分调拨仍有差异或未取得完整的实际收退证据");
			complete = false;
		}
		if (rows.stream().flatMap(row -> row.targets().stream()).anyMatch(target -> target.currentQty() == null)) {
			issues.add("部分调拨入账库存的当前实物量待核");
			complete = false;
		}
		return new Transfers(complete && completeReceipts ? Availability.VERIFIED : Availability.PENDING,
				List.copyOf(rows));
	}

	private Set<String> readable(Collection<String> warehouses, boolean target, Set<String> issues) {
		if (warehouses.isEmpty()) {
			return Set.of();
		}
		try {
			return access.readableWarehouses(warehouses, target);
		} catch (CheckedException failure) {
			issues.add("调拨实际仓授权来源当前不可核对");
			return Set.of();
		}
	}

	/** 构建同侧已获授权仓的精准流水请求，不接受客户端提交的调拨单或流转主键。 */
	private Set<ReceiptLookup> receiptLookups(Query query, List<AllocationFlow> flows, LocalDateTime checkedAt,
	                                        Set<String> authorizedDestinations) {
		Set<ReceiptLookup> lookups = new LinkedHashSet<>();
		for (var flow : flows) {
			if (issued(query, flow, checkedAt)) {
				lookups.add(new ReceiptLookup(query.warehouseCode(), flow.billId(), flow.flowId(), null));
				if (authorizedDestinations.contains(flow.targetWarehouse())) {
					lookups.add(new ReceiptLookup(flow.targetWarehouse(), flow.billId(), flow.flowId(), null));
				}
			} else if (inboundCandidate(query, flow, checkedAt)) {
				lookups.add(new ReceiptLookup(query.warehouseCode(), flow.billId(), null, flow.flowId()));
			}
		}
		return lookups;
	}

	/** 只有新版正式发出与实际扣库同事务落账。历史未扣、溢收补扣或假定流转均不算普通发出。 */
	private boolean issued(Query query, AllocationFlow flow, LocalDateTime checkedAt) {
		return credibleFlow(query, flow, checkedAt) && "out".equals(flow.direction()) && "ISSUE".equals(flow.action())
				&& Objects.equals(query.stockId(), flow.sourceStockId()) && flow.sourceFlowId() == null
				&& flow.targetStockId() == null && Boolean.TRUE.equals(flow.sourceDeducted()) && !flow.duplicateIssue()
				&& flow.issueTime() != null && !flow.issueTime().isAfter(flow.occurredAt())
				&& (inWindow(flow.occurredAt(), query, checkedAt) || beforeObservation(flow.occurredAt(), query));
	}

	private boolean inboundCandidate(Query query, AllocationFlow flow, LocalDateTime checkedAt) {
		return credibleFlow(query, flow, checkedAt) && "in".equals(flow.direction())
				&& flow.action() != null && RECEIPT_ACTIONS.contains(flow.action())
				&& (inWindow(flow.occurredAt(), query, checkedAt) || beforeObservation(flow.occurredAt(), query))
				&& Objects.equals(query.stockId(), "OVER_RETURN".equals(flow.action())
						? flow.sourceStockId() : flow.targetStockId());
	}

	private boolean credibleFlow(Query query, AllocationFlow flow, LocalDateTime checkedAt) {
		return positive(flow.flowId()) && positive(flow.billId()) && StringUtils.hasText(flow.billNo())
				&& warehouseCode(flow.sourceWarehouse()) && warehouseCode(flow.targetWarehouse())
				&& !flow.sourceWarehouse().equals(flow.targetWarehouse()) && "0".equals(flow.deleted())
				&& query.siteCode().equals(flow.site()) && sameMaterial(query, flow.material(), flow.batch(), flow.unit())
				&& positive(flow.qty()) && flow.occurredAt() != null && !flow.occurredAt().isAfter(checkedAt);
	}

	/**
	 * 出库只借调拨发出记录给原行记负数。收货、退回新库存必须沿同一发出流水核出生。
	 * 本仓和目的仓分别核对；当另一侧无权或有缺证时，不把实际收退量补为零。
	 */
	private Transfer outbound(Query query, AllocationFlow flow, LocalDateTime checkedAt,
	                          List<AllocationReceipt> linked, Set<BillWarehouse> unlinked, Set<String> authorized,
	                          boolean completeReceipts, Set<String> issues) {
		if (!issued(query, flow, checkedAt)) {
			Result status = positive(flow.billId()) && "OVER_ISSUE_ADJUST".equals(flow.action())
					? Result.DISCREPANCY : Result.PENDING;
			return transfer(query, flow, checkedAt, Side.OUTBOUND, Side.OUTBOUND, status, flow.flowId(),
					null, null, null, null, null, List.of());
		}
		boolean canReadReceipts = authorized.contains(flow.targetWarehouse());
		if (!canReadReceipts) {
			issues.add("部分调拨去向需要对应实际接收仓权限，已保留原仓扣减证据");
		}
		var returned = settlement(query, flow, checkedAt, linked, unlinked, completeReceipts, true);
		var received = canReadReceipts
				? settlement(query, flow, checkedAt, linked, unlinked, completeReceipts, false)
				: new Settlement(List.of(), null);
		var targets = new ArrayList<>(received.targets());
		targets.addAll(returned.targets());
		BigDecimal receivedQty = received.quantity();
		BigDecimal returnedQty = returned.quantity();
		BigDecimal remaining = null;
		if (receivedQty != null && returnedQty != null) {
			remaining = flow.qty().subtract(receivedQty).subtract(returnedQty);
		}
		Result status = outboundResult(flow.allocationState(), flow.qty(), receivedQty, returnedQty, remaining);
		if (remaining != null && remaining.signum() < 0) {
			issues.add("逐份实收及退回数量超出原发出，须核对原单");
			receivedQty = null;
			returnedQty = null;
		}
		// 单据状态与实物回执未能闭合时，可回看已核正向入账；缺失的另一侧数量保持待核。
		boolean unresolved = status == Result.PENDING || status == Result.DISCREPANCY;
		if (unresolved) {
			receivedQty = positive(receivedQty) ? receivedQty : null;
			returnedQty = positive(returnedQty) ? returnedQty : null;
		}
		BigDecimal signed = beforeObservation(flow.occurredAt(), query) ? null : flow.qty().negate();
		return transfer(query, flow, checkedAt, Side.OUTBOUND, Side.OUTBOUND, status, flow.flowId(), flow.qty(), receivedQty,
				returnedQty, unresolved ? null : remaining,
				signed, targets);
	}

	private Settlement settlement(Query query, AllocationFlow flow, LocalDateTime checkedAt,
	                              List<AllocationReceipt> linked, Set<BillWarehouse> unlinked,
	                              boolean completeReceipts, boolean returning) {
		String warehouse = returning ? flow.sourceWarehouse() : flow.targetWarehouse();
		String action = returning ? "CANCEL_RETURN" : "RECEIVE";
		boolean complete = completeReceipts && !unlinked.contains(new BillWarehouse(flow.billId(), warehouse));
		BigDecimal quantity = BigDecimal.ZERO;
		List<Target> targets = new ArrayList<>();
		for (var row : linked) {
			if (!warehouse.equals(row.warehouse())) {
				continue;
			}
			if (!action.equals(row.action()) || !provedReceipt(query, row, checkedAt)
					|| !Objects.equals(flow.billId(), row.billId()) || !Objects.equals(flow.flowId(), row.sourceFlowId())
					|| row.occurredAt().isBefore(flow.occurredAt())) {
				complete = false;
				continue;
			}
			targets.add(target(row));
			quantity = quantity.add(row.qty());
		}
		return new Settlement(targets, complete ? quantity : null);
	}

	private Result outboundResult(String state, BigDecimal shipped, BigDecimal received,
	                              BigDecimal returned, BigDecimal remaining) {
		if (state != null && DISCREPANCIES.contains(state)) {
			return Result.DISCREPANCY;
		}
		if (state == null || remaining == null || remaining.signum() < 0) {
			return Result.PENDING;
		}
		if (("IN_TRANSIT".equals(state) && remaining.compareTo(shipped) != 0)
				|| ("RECEIVED".equals(state) && returned.signum() != 0)
				|| ("CANCELLED".equals(state) && received.signum() != 0)) {
			return Result.PENDING;
		}
		if (remaining.signum() == 0 && (TERMINAL.contains(state) || IN_FLIGHT.contains(state)
				|| "RETURN_PENDING".equals(state))) {
			return returned.signum() > 0 ? Result.RETURNED : Result.POSTED;
		}
		if (IN_FLIGHT.contains(state)) {
			return Result.IN_TRANSIT;
		}
		return "RETURN_PENDING".equals(state) ? Result.RETURN_PENDING : Result.PENDING;
	}

	/** 入库种子必须核到原库存本身的出生主键，单据操作侧和库存增减方向分别给出。 */
	private Transfer inbound(Query query, AllocationFlow flow, LocalDateTime checkedAt, AllocationReceipt receipt) {
		boolean returning = flow.action() != null && RETURN_ACTIONS.contains(flow.action());
		Side billSide = returning ? Side.OUTBOUND : Side.INBOUND;
		if (!inboundCandidate(query, flow, checkedAt) || !provedReceipt(query, receipt, checkedAt)
				|| !Objects.equals(receipt.provedStockId(), query.stockId())
				|| !Objects.equals(flow.sourceFlowId(), receipt.provedSourceFlowId())) {
			return transfer(query, flow, checkedAt, Side.INBOUND, billSide, Result.PENDING, null,
					null, null, null, null, null, List.of());
		}
		Result result = returning ? Result.RETURNED : Result.POSTED;
		BigDecimal signed = beforeObservation(flow.occurredAt(), query) ? null : receipt.qty();
		return transfer(query, flow, checkedAt, Side.INBOUND, billSide, result, receipt.provedSourceFlowId(), null,
				returning ? null : receipt.qty(), returning ? receipt.qty() : null, null, signed,
				List.of(target(receipt)));
	}

	private boolean provedReceipt(Query query, AllocationReceipt row, LocalDateTime checkedAt) {
		return row != null && "VERIFIED".equals(row.originStatus()) && positive(row.provedStockId())
				&& positive(row.provedSourceFlowId()) && Objects.equals(row.provedSourceFlowId(), row.sourceFlowId())
				&& positive(row.qty()) && StringUtils.hasText(row.site())
				&& sameMaterial(query, row.material(), row.batch(), row.unit())
				&& row.occurredAt() != null && !row.occurredAt().isAfter(checkedAt);
	}

	private Target target(AllocationReceipt row) {
		boolean archived = "1".equals(row.deleted());
		return new Target(id(row.provedStockId()), row.warehouse(), row.site(), id(row.flowId()), row.action(),
				amount(row.qty()), amount(archived ? BigDecimal.ZERO : row.currentQty()), archived, row.occurredAt());
	}

	private Transfer transfer(Query query, AllocationFlow flow, LocalDateTime checkedAt, Side side, Side billSide,
	                          Result status, Long lineId,
	                          BigDecimal shipped, BigDecimal received, BigDecimal returned, BigDecimal inTransit,
	                          BigDecimal signed, List<Target> targets) {
		return new Transfer(id(flow.billId()), flow.billNo(), side, billSide, query.warehouseCode(), id(lineId),
				id(flow.flowId()), flow.action(), flow.allocationState(), status, amount(shipped), amount(received),
				amount(returned), amount(inTransit), amount(signed), flow.occurredAt(),
				effectTiming(flow.occurredAt(), query, checkedAt), List.copyOf(targets));
	}
}
