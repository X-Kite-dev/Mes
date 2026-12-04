package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesSubstituteReceiptPage;
import com.kitex.mom.mes.mapper.MesReceiptFeedTraceMapper;
import com.kitex.mom.plan.dto.PlanMatMrpReconcileQueryDTO;
import com.kitex.mom.plan.feign.RemotePlanMatMrpReconcileService;
import com.kitex.mom.wms.api.feign.RemoteMaterialReservationService;
import com.kitex.mom.wms.dto.WmsMaterialReservationLedgerQueryDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 为计划员核实原需求、正式替代预留和车间收料之间的关系；各领域通过自己的只读入口提供原件。 */
@Service
@RequiredArgsConstructor
public class MesSubstituteReceiptQuery {

	private final MesActualFactoryAccessService access;
	private final RemotePlanMatMrpReconcileService plans;
	private final RemoteMaterialReservationService reservations;
	private final MesReceiptFeedTraceMapper trace;

	/** 只沿当前组织、所选需求行及其原预留追溯。批准已换号时要求先回到需求页刷新。 */
	public MesSubstituteReceiptPage read(long mrpId, String reservationNo, String actual, Long notice, Long receipt) {
		String factory = access.require("read");
		long tenant = TenantContextHolder.getTenantId();
		if (mrpId <= 0 || reservationNo == null || reservationNo.isBlank() || actual == null || actual.isBlank()
				|| (notice != null && notice <= 0)
				|| (receipt != null && (receipt <= 0 || notice == null))) {
			throw new CheckedException("请选择原需求的替代分配与有效签收游标");
		}
		var demand = one(plans.evidence(new PlanMatMrpReconcileQueryDTO().setSourceIds(Set.of(mrpId))), "PLAN 原需求");
		if (!Objects.equals(demand.getSourceId(), mrpId) || !factory.equals(demand.getFactoryCode())
				|| !reservationNo.equals(demand.getReservationNo())
				|| !("APPROVED".equals(demand.getSubstituteStatus()) || "PARTIAL_APPROVED".equals(demand.getSubstituteStatus()))) {
			throw new CheckedException("替代批准或工厂已变化，请刷新原需求");
		}
		var ledger = one(reservations.ledgers(new WmsMaterialReservationLedgerQueryDTO()
				.setReservationNos(Set.of(reservationNo))), "WMS 原预留");
		if (!reservationNo.equals(ledger.getReservationNo()) || !Objects.equals(ledger.getSourceId(), mrpId)
				|| !"PLAN_MRP_SUBSTITUTE".equals(ledger.getSourceType()) || !factory.equals(ledger.getFactoryCode())
				|| ledger.getLines() == null) {
			throw new CheckedException("WMS 预留未能核对到所选工厂的原替代需求");
		}
		String requirement = demand.getRequirementMatCode();
		var allocations = ledger.getLines().stream()
				.filter(Objects::nonNull)
				.filter(line -> actual.equals(line.getActualMatCode()) && Objects.equals(requirement, line.getRequirementMatCode()))
				.toList();
		if (requirement == null || requirement.isBlank() || requirement.equals(actual) || allocations.size() != 1) {
			throw new CheckedException("原预留未找到唯一的需求料与替代料分配");
		}
		var allocation = allocations.get(0);
		var rows = trace.substituteReceipts(tenant, factory, reservationNo, requirement, actual, notice, receipt);
		return new MesSubstituteReceiptPage(Long.toString(mrpId), Long.toString(tenant), factory, reservationNo,
				requirement, actual, number(allocation.getSubstituteRatio()), number(allocation.getConsumedNum()),
				number(allocation.getReturnedNum()), rows.stream().limit(20).toList(), rows.size() > 20);
	}

	private static <T> T one(R<List<T>> reply, String source) {
		if (reply == null || !reply.isOk() || reply.getData() == null || reply.getData().size() != 1
				|| reply.getData().get(0) == null) {
			throw new CheckedException(source + "未返回唯一记录，请重新核对");
		}
		return reply.getData().get(0);
	}

	private static String number(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}
}
