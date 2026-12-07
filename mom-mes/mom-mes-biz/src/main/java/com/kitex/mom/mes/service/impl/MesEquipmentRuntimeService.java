package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesEquipmentRuntimeDTO.Observation;
import com.kitex.mom.mes.dto.MesEquipmentRuntimeDTO.Row;
import com.kitex.mom.mes.dto.MesEquipmentRuntimeDTO.View;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Scope;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import com.kitex.mom.mes.mapper.MesEquipmentRuntimeMapper;
import com.kitex.mom.mes.mapper.MesEquipmentRuntimeMapper.Fact;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import static com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.timeText;

/** 核原生产段内具备完整、单一物理设备归属的运行及停机秒。 */
@Service
@RequiredArgsConstructor
public class MesEquipmentRuntimeService {

	private static final int MAX_SEGMENTS = 20000;
	private final MesProductionTimeService productionTime;
	private final MesEquipmentRuntimeMapper mapper;
	private final ObjectMapper json;

	/**
	 * 沿原工单条件读取设备机时。已核秒数与待核段落在同一快照中计算后再分页。
	 *
	 * @param input 生产工时的工单、实际派工和日期范围
	 * @param detail 原生产段主键，有值时附带该段原网关观察
	 * @return 原范围的实际设备秒数和明细
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View statistics(Query input, Long detail) {
		var access = productionTime.readScope(input);
		Query scope = access.query();
		if (scope.getIdentifier() != null || "WORKPIECE".equals(scope.getGroupBy())) {
			throw new CheckedException("设备机时须按工单、工序或派工查询");
		}
		if (scope.getStartTime().getNano() % 1000 != 0 || scope.getEndTime().getNano() % 1000 != 0) {
			throw new CheckedException("机时范围最多支持六位小数秒");
		}
		List<Fact> facts;
		try {
			facts = mapper.facts(access.tenant(), access.factory(), scope, access.observedAt().truncatedTo(ChronoUnit.MICROS), detail);
		} catch (DataAccessException unavailable) {
			throw new CheckedException("设备机时原件暂不可读，请核对数据库升级和查询授权", unavailable);
		}
		if (facts.size() > MAX_SEGMENTS) {
			throw new CheckedException("原生产段超过20000条，请缩小工单或日期范围");
		}
		if (detail != null && (facts.size() != 1 || !detail.toString().equals(facts.get(0).segmentId()))) {
			throw new CheckedException("原生产段不属于所选授权范围");
		}
		var proven = facts.stream().filter(fact -> fact.reason() == null).toList();
		String running = total(proven.stream().map(Fact::runSeconds).toList());
		String stopped = total(proven.stream().map(Fact::stopSeconds).toList());
		int start = detail == null ? (int) Math.min((long) (scope.getDetailPage() - 1) * scope.getDetailSize(), facts.size()) : 0;
		int end = Math.min(start + scope.getDetailSize(), facts.size());
		return new View(access.tenant().toString(), access.factory(), Scope.from(scope), facts.size(), facts.size() - proven.size(),
				running, stopped, facts.subList(start, end).stream().map(this::row).toList());
	}

	/** 按原有效段精确相加，确认全停机的段仍保留零运行秒。 */
	private String total(List<BigDecimal> values) {
		if (values.isEmpty()) {
			return null;
		}
		if (values.stream().anyMatch(Objects::isNull)) {
			throw new CheckedException("设备机时待核状态与原数量不一致");
		}
		return decimal(values.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
	}

	private String decimal(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}

	private Row row(Fact f) {
		return new Row(f.segmentId(), f.arrangeId(), f.taskCode(), f.operationCode(), f.arrangeCode(), f.deviceCode(),
				timeText(f.windowFrom()), timeText(f.windowTo()), decimal(f.runSeconds()), decimal(f.stopSeconds()),
				f.reason(), f.observationCount().toString(), observations(f.sourceJson()));
	}

	/** 下钻沿实际设备属性及原始边缘号展示，解析异常不能转成无来源。 */
	private List<Observation> observations(String value) {
		if (value == null) {
			return List.of();
		}
		try {
			return json.readValue(value, new TypeReference<List<Observation>>() { });
		} catch (JsonProcessingException malformed) {
			throw new CheckedException("原设备观察格式无法核对", malformed);
		}
	}
}
