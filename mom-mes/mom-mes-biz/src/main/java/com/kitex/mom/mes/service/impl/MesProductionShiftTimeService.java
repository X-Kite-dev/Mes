package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Result;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Scope;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** 将当前授权原工时读快照与带来源的班次窗口对账，不更改派工或人工申报。 */
@Service
@RequiredArgsConstructor
public class MesProductionShiftTimeService {

	private static final String CONTRACT = "MES_PRODUCTION_SHIFT_TIME_V1";

	private final MesProductionTimeService productionTime;
	private final MesProductionShiftCalendar calendar;

	/**
	 * 在同一 MES 快照内读取工时和已接班凭证。MDM 当前值独立标识为参考。
	 *
	 * @param input 原工单、工序、派工、实物或期间范围
	 * @param bucketKey 可选分组键，选择后仅改变证据分页范围
	 * @return 原工时总量、互斥班次分组、裁切来源及待核原因
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Result statistics(Query input, String bucketKey) {
		validateKey(bucketKey);
		var snapshot = productionTime.capture(input);
		var query = snapshot.query();
		if (query.getStartTime().getNano() % 1000 != 0 || query.getEndTime().getNano() % 1000 != 0) {
			throw new CheckedException("工时范围最多支持六位小数秒");
		}
		long tenant = TenantContextHolder.getTenantId();
		var observed = snapshot.observedAt().truncatedTo(ChronoUnit.MICROS);
		var windows = calendar.resolve(tenant, snapshot.factory(), query.getStartTime(), query.getEndTime());
		var clock = new MesProductionTimeCalculator();
		var rows = clock.clipAndSort(query, snapshot.facts(), observed);
		var allocation = new MesProductionShiftTimeCalculator().allocate(query, windows.windows(), rows, bucketKey, clock);
		var gaps = new ArrayList<>(windows.gaps());
		if (snapshot.orphaned() > 0) {
			gaps.add("有 " + snapshot.orphaned() + " 条同组织来源缺精确原派工关联，未计入工时。");
		}
		return new Result(CONTRACT, Long.toString(tenant), snapshot.factory(), Scope.from(query),
				MesProductionShiftTimeDTO.timeText(observed), bucketKey,
				clock.summarize(rows), allocation.buckets(), allocation.details(), allocation.detailTotal(),
				List.copyOf(gaps));
	}

	private void validateKey(String key) {
		if (key != null && (key.isBlank() || key.length() > 120 || key.chars().anyMatch(Character::isISOControl))) {
			throw new CheckedException("班次分组键无效，请重新选择");
		}
	}
}
