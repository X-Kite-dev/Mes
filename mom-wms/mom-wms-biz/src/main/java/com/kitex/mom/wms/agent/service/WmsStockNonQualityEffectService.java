package com.kitex.mom.wms.agent.service;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.wms.agent.mapper.WmsStockNonQualityEffectsMapper;
import com.kitex.mom.wms.agent.mapper.WmsStockNonQualityEffectsMapper.CountFlow;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Availability;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Count;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Evidence;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Query;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Result;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Side;
import com.kitex.mom.wms.agent.service.WmsAgentFactoryAccessService.Scope;
import com.kitex.mom.wms.enums.menu.LiveStockMenuTypeEnum;
import com.kitex.mom.wms.service.WmsMobileWarehouseAccess;
import com.kitex.mom.wms.service.impl.WmsLiveStockReadAccess;
import com.kitex.mom.wms.service.inventoryapproval.WmsInventoryApprovalRecoveryAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 对同一调查原库存行重采普通调拨和盘点损益的实际凭证，供 Agent 按原事实复核。 */
@Service
@RequiredArgsConstructor
public class WmsStockNonQualityEffectService {

	private static final int MAX_COUNT_FLOWS = 100;
	// 输入来自库存 decimal 投影。限制展开长度，仍容纳所有有限 double 库存值。
	private static final int MAX_DECIMAL_DIGITS = 400;

	private final WmsAgentFactoryAccessService factoryAccess;
	private final WmsMobileWarehouseAccess actualFactoryAccess;
	private final WmsLiveStockReadAccess stockAccess;
	private final WmsInventoryApprovalRecoveryAccess countAccess;
	private final WmsStockNonQualityEffectsMapper mapper;
	private final WmsStockAllocationEffects allocationEffects;

	/** 本次盘点损益的原仓读取范围与已核流水。 */
	private record Counts(Availability availability, List<Count> rows) {
	}

	/**
	 * 使用同一只读数据库快照核原仓库存和各正式凭证。工厂、实际仓及原库存身份通过后才读取业务历史。
	 *
	 * @param query 原调查冻结的库存主键、组织、物性、数量和取证时间
	 * @return 原行现存、调拨与盘点证据及读取缺口；原工厂或仓权限无效时拒绝请求
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Evidence read(Query query) {
		if (query == null || !warehouseCode(query.factoryCode()) || !warehouseCode(query.warehouseCode())
				|| !positive(query.stockId()) || query.observedAt() == null || !StringUtils.hasText(query.siteCode())
				|| !StringUtils.hasText(query.materialCode()) || !StringUtils.hasText(query.unit())
				|| query.originalQty() == null || query.originalQty().precision() > MAX_DECIMAL_DIGITS
				|| Math.abs((long) query.originalQty().scale()) > MAX_DECIMAL_DIGITS) {
			throw new CheckedException("请按原调查冻结的库存身份、取证时间和实物数量复核库存");
		}
		var scope = factoryAccess.requireRead(query.factoryCode());
		actualFactoryAccess.requireFactory(false);
		stockAccess.requireView(LiveStockMenuTypeEnum.STOCK_DETAIL, query.warehouseCode());
		LocalDateTime checkedAt = LocalDateTime.now();
		if (query.observedAt().isAfter(checkedAt)) {
			throw new CheckedException("原库存调查取证时间晚于本次复核时刻");
		}
		Set<String> issues = new LinkedHashSet<>();
		var stock = mapper.stock(scope, query);
		if (stock == null || !query.siteCode().equals(stock.site())
				|| !sameMaterial(query, stock.material(), stock.batch(), stock.unit())
				|| !("0".equals(stock.deleted()) || "1".equals(stock.deleted()))) {
			issues.add("原库存行不存在，或现存原件的物料、批次、单位、库位或归档标志待核");
			return evidence(scope, query, checkedAt, null, null,
					new WmsStockAllocationEffects.Transfers(Availability.PENDING, List.of()),
					new Counts(Availability.PENDING, List.of()), issues);
		}
		boolean archived = "1".equals(stock.deleted());
		BigDecimal currentQty = archived ? BigDecimal.ZERO : stock.qty();
		if (currentQty == null) {
			issues.add("原库存行当前实物数量待核");
		}
		// PostgreSQL 流水时间精确到微秒，边界内同一微秒保留作待核，避免参数四舍五入丢弃候选。
		LocalDateTime since = query.observedAt().truncatedTo(ChronoUnit.MICROS);
		var transfers = allocationEffects.read(scope, query, since, checkedAt, issues);
		var counts = counts(scope, query, since, checkedAt, issues);
		return evidence(scope, query, checkedAt, currentQty, archived, transfers, counts, issues);
	}

	private Counts counts(Scope scope, Query query, LocalDateTime since, LocalDateTime checkedAt, Set<String> issues) {
		try {
			if (!countAccess.allowed(query.warehouseCode(), "view")) {
				issues.add("盘点损益凭证需要本仓实际盘点查看权限");
				return new Counts(Availability.UNAVAILABLE, List.of());
			}
		} catch (CheckedException failure) {
			issues.add("盘点的实际仓授权来源当前不可核对");
			return new Counts(Availability.UNAVAILABLE, List.of());
		}
		if (!mapper.canReadCountApprovals()) {
			issues.add("正式盘点差异审批账当前不可读");
			return new Counts(Availability.UNAVAILABLE, List.of());
		}
		var rows = new ArrayList<Count>();
		var outbound = mapper.countFlows(scope, query, true, since, MAX_COUNT_FLOWS + 1);
		var inbound = mapper.countFlows(scope, query, false, since, MAX_COUNT_FLOWS + 1);
		outbound.forEach(flow -> rows.add(count(query, flow, Side.OUTBOUND, checkedAt)));
		inbound.stream().map(flow -> count(query, flow, Side.INBOUND, checkedAt)).filter(Objects::nonNull)
				.forEach(rows::add);
		rows.sort(Comparator.comparing(Count::occurredAt, Comparator.nullsFirst(Comparator.naturalOrder()))
				.thenComparing(Count::flowId));
		boolean complete = rows.size() <= MAX_COUNT_FLOWS && inbound.size() <= MAX_COUNT_FLOWS;
		if (!complete) {
			issues.add("原库存盘点损益流水超过单次核对范围，请沿原盘点单分段核对");
		}
		if (rows.stream().anyMatch(row -> row.status() == Result.PENDING)) {
			issues.add("部分盘点需核对正式调账、原单关联或逐库存行的实物流水");
			complete = false;
		}
		return new Counts(complete ? Availability.VERIFIED : Availability.PENDING,
				List.copyOf(rows.subList(0, Math.min(rows.size(), MAX_COUNT_FLOWS))));
	}

	/** 盘点差额来自原计划汇总，每条原行只采纳自身经过物性与正式入账核实的流水份额。 */
	private Count count(Query query, CountFlow flow, Side side, LocalDateTime checkedAt) {
		Boolean effectInWindow = effectTiming(flow.occurredAt(), query, checkedAt);
		boolean historicalBirth = side == Side.INBOUND && Boolean.FALSE.equals(effectInWindow);
		BigDecimal signed = null;
		if (flow.formallyPosted() && positive(flow.qty()) && (Boolean.TRUE.equals(effectInWindow) || historicalBirth)
				&& query.siteCode().equals(flow.site()) && sameMaterial(query, flow.material(), flow.batch(), flow.unit())) {
			signed = side == Side.OUTBOUND ? flow.qty().negate() : flow.qty();
		}
		if (historicalBirth && signed == null) {
			return null;
		}
		return new Count(id(flow.planId()), flow.planNo(), id(flow.lineId()), id(flow.billId()), flow.billNo(),
				id(flow.billLineId()), id(flow.flowId()), query.warehouseCode(), side,
				signed == null ? Result.PENDING : Result.POSTED, amount(signed), flow.occurredAt(), effectInWindow);
	}

	private Evidence evidence(Scope scope, Query query, LocalDateTime checkedAt, BigDecimal currentQty, Boolean archived,
	                          WmsStockAllocationEffects.Transfers transfers, Counts counts, Set<String> issues) {
		return new Evidence(id(scope.tenantId()), scope.factoryCode(), query.warehouseCode(), id(query.stockId()),
				query.siteCode(), query.materialCode(), query.batch(), query.unit(), amount(query.originalQty()),
				query.observedAt(), checkedAt, amount(currentQty), archived, transfers.availability(), counts.availability(),
				transfers.rows(), counts.rows(), List.copyOf(issues));
	}

	static boolean sameMaterial(Query query, String material, String batch, String unit) {
		return query.materialCode().equals(material) && query.unit().equals(unit) && Objects.equals(query.batch(), batch);
	}

	static boolean inWindow(LocalDateTime at, Query query, LocalDateTime checkedAt) {
		var observed = query.observedAt();
		return at != null && at.isAfter(observed) && !at.isAfter(checkedAt)
				&& (observed.getNano() != 0 || !at.truncatedTo(ChronoUnit.SECONDS).equals(observed));
	}

	/** 秒级旧快照的同秒入账及微秒边界相同的流水时序保留空值。 */
	static Boolean effectTiming(LocalDateTime at, Query query, LocalDateTime checkedAt) {
		if (inWindow(at, query, checkedAt)) {
			return true;
		}
		return beforeObservation(at, query) ? false : null;
	}

	static boolean beforeObservation(LocalDateTime at, Query query) {
		return at != null && at.isBefore(query.observedAt().truncatedTo(ChronoUnit.MICROS));
	}

	/** 仓码可作为实际菜单证明的路由段，不接收通配、相对路径或不可见字符。 */
	static boolean warehouseCode(String code) {
		return code != null && !code.isBlank() && code.length() <= 100 && code.equals(code.strip())
				&& !".".equals(code) && !"..".equals(code)
				&& code.codePoints().noneMatch(c -> Character.isISOControl(c)
						|| (c != ' ' && (Character.isWhitespace(c) || Character.isSpaceChar(c)))
						|| "/\\?#%*".indexOf(c) >= 0);
	}

	static boolean positive(Long value) {
		return value != null && value > 0;
	}

	static boolean positive(BigDecimal value) {
		return value != null && value.signum() > 0;
	}

	static String id(Long value) {
		return value == null ? null : value.toString();
	}

	static String amount(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}
}
