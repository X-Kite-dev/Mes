package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO.Interval;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO.Line;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO.Movement;
import com.kitex.mom.mes.dto.MesWarehouseFeedBalanceDTO.Range;
import com.kitex.mom.mes.mapper.MesReceiptFeedTraceMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** 为领料与线边签收岗位核算原库存的逐笔投料；跨库存合投只归属可由数量守恒证明的份额。 */
@Service
@RequiredArgsConstructor
public class MesReceiptFeedTraceService {

	private final MesActualFactoryAccessService access;
	private final MesReceiptFeedTraceMapper trace;
	private final MesTaskMapper tasks;

	/** 读取一笔签收的原库存与去向。游标为上一页末笔出库流水号，库存和投料数取自同一快照。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesReceiptFeedTraceDTO read(long notice, long receipt, Long before) {
		String factory = access.require("read");
		long tenant = TenantContextHolder.getTenantId();
		if (notice <= 0 || receipt <= 0 || (before != null && before <= 0)) {
			throw new CheckedException("签收来源或续页流水号无效");
		}
		var origins = trace.origin(tenant, factory, notice, receipt);
		if (origins.size() != 1) {
			throw new CheckedException("该收料通知下未找到唯一的原签收及其入库来源");
		}
		var origin = origins.get(0);
		if (origin.stockId() == null) {
			return new MesReceiptFeedTraceDTO(origin, List.of(), false);
		}
		var rows = trace.movements(tenant, factory, Long.parseLong(origin.stockId()), receipt,
				origin.material(), origin.unit(), before);
		var page = rows.stream().limit(20).toList();
		var orders = page.stream().filter(row -> row.proven()
						&& MesFeedDemandBalances.relevant(row.requirement(), row.material(), row.substitute()))
				.map(Movement::taskCode).filter(Objects::nonNull).collect(Collectors.toSet());
		var units = new MesFeedDemandBalances(tasks, tenant, factory, orders);
		return new MesReceiptFeedTraceDTO(origin, page.stream().map(row -> line(row, origin.unit(), units)).toList(),
				rows.size() > page.size());
	}

	/** 已入账撤回按原流水确定；未指定逐源耗用时，用整笔投料的净耗及剩余量推导各来源的边界。 */
	private Line line(Movement row, String unit, MesFeedDemandBalances units) {
		String flow = row.outflowId().toString();
		String feed = Objects.toString(row.feedId(), null);
		BigDecimal taken = row.issued();
		BigDecimal posted = row.sourcePosted();
		if (!row.proven() || taken == null || taken.signum() <= 0 || row.feedQuantity() == null
				|| row.feedUsed() == null || row.feedUsed().signum() < 0 || posted.signum() < 0
				|| posted.compareTo(taken) > 0 || row.posted().compareTo(posted) < 0
				|| row.feedQuantity().subtract(row.posted()).compareTo(taken.subtract(posted)) < 0
				|| row.feedQuantity().subtract(row.posted()).compareTo(row.feedUsed()) < 0) {
			return new Line(flow, feed, row.taskCode(), row.arrangeCode(), number(taken), null, null, null,
					null, null, null, null, null, "原投料来源或逐笔数量待核");
		}
		BigDecimal net = taken.subtract(posted);
		BigDecimal feedRemaining = row.feedQuantity().subtract(row.posted()).subtract(row.feedUsed());
		Range remaining = Range.forSource(net, row.feedUsed(), feedRemaining);
		BigDecimal lower = new BigDecimal(remaining.minimum());
		BigDecimal upper = new BigDecimal(remaining.maximum());
		var used = new Interval(number(net.subtract(upper)), number(net.subtract(lower)));
		var demand = units.read(row.taskCode(), row.requirement(), row.material(), row.substitute(),
				row.ratio(), unit, row.feedUsed(), posted, lower);
		Interval demandRange = demand != null && demand.issue() == null
				? new Interval(demand.remaining(), MesFeedDemandBalances.equivalent(upper, row.ratio())) : null;
		var demandUsed = demandRange == null ? null : new Interval(
				MesFeedDemandBalances.equivalent(net.subtract(upper), row.ratio()),
				MesFeedDemandBalances.equivalent(net.subtract(lower), row.ratio()));
		return new Line(flow, feed, row.taskCode(), row.arrangeCode(), number(taken), number(posted), used,
				new Interval(remaining.minimum(), remaining.maximum()), demandRange, demandUsed, number(row.feedUsed()),
				demand == null ? null : demand.used(),
				demand == null ? null : demand.unit(), demand == null ? null : demand.issue());
	}

	private static String number(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}
}
