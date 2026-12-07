package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.Context;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.Day;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.Evidence;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.Material;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.View;
import com.kitex.mom.mes.mapper.MesWipHistoryStore;
import com.kitex.mom.mes.mapper.MesWipHistoryStore.Balance;
import com.kitex.mom.mes.mapper.MesWipHistoryStore.EventRow;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 在制历史从真实开账起按原单位统计线边、受限和在途。 */
@Service
@RequiredArgsConstructor
public class MesWipHistoryService {

	private static final int MAX_GROUPS = 500;
	private static final Set<Integer> PAGE_SIZES = Set.of(20, 50, 100);
	private final MesActualFactoryAccessService access;
	private final MesWipHistoryStore store;

	/** 当前工厂实际历史采集起点和可查日期。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Context context() {
		String factory = access.require("read");
		try {
			var time = store.time();
			if (time == null || time.openingAt().isAfter(time.observedAt())) {
				throw new CheckedException("在制历史开账时间待核");
			}
			return new Context(TenantContextHolder.getTenantId().toString(), factory, time.openingAt(),
					time.openingAt().toLocalDate(), time.observedAt().toLocalDate(), time.observedAt());
		} catch (DataAccessException unavailable) {
			throw new CheckedException("在制历史尚未就绪，请核对第560节开账及权限", unavailable);
		}
	}

	/** 按实际物料和单位读取所选日余额，最多连续31天。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View view(LocalDate from, LocalDate to, String material) {
		var context = context();
		validateRange(context, from, to);
		String filter = material == null || material.isBlank() ? null : code(material.strip());
		Map<Key, List<Balance>> groups = new LinkedHashMap<>();
		try {
			for (var row : store.balances(Long.valueOf(context.tenantId()), context.factoryCode(), from, to, filter)) {
				groups.computeIfAbsent(new Key(row.material(), row.unit()), ignored -> new ArrayList<>()).add(row);
			}
		} catch (DataAccessException unavailable) {
			throw new CheckedException("暂时无法核对历史在制原账", unavailable);
		}
		if (groups.size() > MAX_GROUPS) {
			throw new CheckedException("物料单位分组超过500，请按物料缩小范围");
		}
		var materials = groups.entrySet().stream().map(group -> material(group.getKey(), group.getValue(), context.today())).toList();
		return new View(context, from, to, filter, materials);
	}

	/** 按原日、物料和单位回查已记账变动，分页前稳定核来源范围。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Evidence evidence(LocalDate day, String material, String unit, int page, int size) {
		var context = context();
		validateRange(context, day, day);
		if (page <= 0 || !PAGE_SIZES.contains(size)) {
			throw new CheckedException("原件分页支持每页20、50或100笔");
		}
		String materialCode = code(material);
		String originalUnit = code(unit);
		var tenant = Long.valueOf(context.tenantId());
		long offset = (long) (page - 1) * size;
		try {
			var rows = store.evidence(tenant, context.factoryCode(), day, materialCode, originalUnit, offset, size);
			// 直达超出末页时仍返回完整匹配数量，方便回到有原件的页。
			long total = rows.isEmpty() && offset > 0
					? count(store.evidence(tenant, context.factoryCode(), day, materialCode, originalUnit, 0, 1))
					: count(rows);
			return new Evidence(context, day, materialCode, originalUnit, page, size, Long.toString(total),
					rows.stream().map(EventRow::event).toList());
		} catch (DataAccessException unavailable) {
			throw new CheckedException("暂时无法核对该日的在制变动原件", unavailable);
		}
	}

	private long count(List<EventRow> rows) {
		return rows.isEmpty() ? 0 : rows.get(0).count();
	}

	/** 平均日末逐日核数量完整性，今日暂计不进入平均。 */
	private Material material(Key key, List<Balance> balances, LocalDate today) {
		List<Day> days = balances.stream().map(row -> point(row, today)).toList();
		var closed = days.stream().filter(row -> !row.provisional()).toList();
		String average = null;
		if (!closed.isEmpty() && closed.stream().noneMatch(Day::pending)) {
			var sum = closed.stream().map(row -> new BigDecimal(row.total())).reduce(BigDecimal.ZERO, BigDecimal::add);
			average = text(sum.divide(BigDecimal.valueOf(closed.size()), 8, RoundingMode.HALF_UP));
		}
		return new Material(key.material(), key.unit(), days.get(days.size() - 1), average, closed.size(), days);
	}

	private Day point(Balance row, LocalDate today) {
		var invalid = row.invalidRows() != 0 || row.line().signum() < 0 || row.transit().signum() < 0
				|| row.restricted().signum() < 0 || row.restricted().compareTo(row.line()) > 0;
		return new Day(row.day(), invalid ? null : text(row.line()), invalid ? null : text(row.transit()),
				invalid ? null : text(row.restricted()), invalid ? null : text(row.line().add(row.transit())),
				Long.toString(row.invalidRows()), invalid, today.equals(row.day()));
	}

	private String text(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	private void validateRange(Context context, LocalDate from, LocalDate to) {
		if (from == null || to == null || from.isBefore(context.firstDay()) || to.isAfter(context.today())
				|| to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 31) {
			throw new CheckedException("日期须在历史开账日至今天之间，最多连续31天");
		}
	}

	private String code(String raw) {
		if (raw == null || raw.length() > 200 || raw.chars().anyMatch(Character::isISOControl)) {
			throw new CheckedException("物料或单位编码不合法");
		}
		return raw;
	}

	private record Key(String material, String unit) {
	}
}
