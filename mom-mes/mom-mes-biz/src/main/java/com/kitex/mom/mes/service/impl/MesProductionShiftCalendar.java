package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.dto.MdmShiftOccurrence;
import com.kitex.mom.mdm.entity.MdmCalendarEntity;
import com.kitex.mom.mdm.entity.MdmClassesEntity;
import com.kitex.mom.mdm.feign.RemoteCalendarService;
import com.kitex.mom.mdm.feign.RemoteClassesService;
import com.kitex.mom.mes.mapper.MesShiftHandoverMapper;
import com.kitex.mom.mes.mapper.MesShiftHandoverMapper.FormalShiftWindow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 读取已接班的原窗口及当前工作日历，保留证据的不同效力。调用方必须先核实际工厂权限。 */
@Service
@RequiredArgsConstructor
class MesProductionShiftCalendar {

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final DateTimeFormatter SHIFT_DATE_CODE = DateTimeFormatter.ofPattern("yyMMdd");
	private static final int MAX_HANDOVERS = 2000;
	private static final int MAX_WINDOWS = 5000;

	private final MesShiftHandoverMapper handovers;
	private final RemoteCalendarService calendar;
	private final RemoteClassesService classes;

	enum Source {
		FROZEN_HANDOVER, CALENDAR_REFERENCE, UNVERIFIED
	}

	/** 班次候选或因正式凭证损坏而需保留的实际边界。 */
	record Window(Source source, MdmShiftOccurrence occurrence, LocalDateTime start, LocalDateTime end) {
		static Window dated(Source source, MdmShiftOccurrence occurrence) {
			return new Window(source, occurrence, occurrence.windowStart(), occurrence.windowEnd());
		}
	}

	/** 同一次读取的原窗口、当前参考及不可补造的缺口。 */
	record Resolution(List<Window> windows, List<String> gaps) {
	}

	private record RuleDay(String ruleId, LocalDate date) {
		static RuleDay of(MdmShiftOccurrence occurrence) {
			return new RuleDay(occurrence.ruleId(), occurrence.shiftDate());
		}
	}

	private record FrozenDefinition(RuleDay day, String code, LocalDateTime start, LocalDateTime end) {
		static FrozenDefinition of(MdmShiftOccurrence occurrence) {
			return new FrozenDefinition(RuleDay.of(occurrence), occurrence.shiftCode(),
					occurrence.windowStart(), occurrence.windowEnd());
		}
	}

	private record FrozenKeys(Set<String> codes, Set<RuleDay> rules) {
		boolean covers(MdmShiftOccurrence occurrence) {
			return codes.contains(occurrence.shiftCode()) || rules.contains(RuleDay.of(occurrence));
		}
	}

	/**
	 * 读取会影响时窗的班次。前一日夜班可能进入查询日，接班原窗口即使在查询起点之前结束也要核同日期规则。
	 *
	 * @param tenant 已认证租户
	 * @param factory 已核读取权限的实际工厂
	 * @param start 开始含
	 * @param end 结束不含
	 * @return 已核组织和窗口的候选，附需要岗位核对的缺口
	 */
	Resolution resolve(long tenant, String factory, LocalDateTime start, LocalDateTime end) {
		LocalDate firstDate = start.toLocalDate().minusDays(1);
		LocalDate lastDate = end.minusNanos(1).toLocalDate();
		Set<String> gaps = new LinkedHashSet<>();
		List<Window> windows = new ArrayList<>();
		FrozenKeys frozen = readFrozen(tenant, factory, firstDate, lastDate, windows, gaps);
		readReferences(tenant, factory, start, end, firstDate, lastDate, frozen, windows, gaps);
		return new Resolution(List.copyOf(windows), List.copyOf(gaps));
	}

	/** 正式班次同码可由多个原派工集合重复证明；窗口不一致时整段说明待核。 */
	private FrozenKeys readFrozen(long tenant, String factory, LocalDate first, LocalDate last, List<Window> windows,
			Set<String> gaps) {
		if (!handovers.formalShiftWindowReady()) {
			gaps.add("当前数据库尚无正式接班班次凭证，现行班历仅供参考。");
			return new FrozenKeys(Set.of(), Set.of());
		}
		var rows = handovers.acceptedShiftWindows(tenant, factory, first.atStartOfDay(), last.plusDays(1).atStartOfDay(),
				MAX_HANDOVERS + 1);
		if (rows == null || rows.size() > MAX_HANDOVERS) {
			throw new CheckedException("已接班凭证超过读取上限或未能完整取得，请缩小时间范围后重试");
		}
		Map<FrozenDefinition, MdmShiftOccurrence> definitions = new LinkedHashMap<>();
		for (FormalShiftWindow row : rows) {
			MdmShiftOccurrence occurrence = frozenOccurrence(tenant, factory, row);
			if (occurrence != null) {
				definitions.putIfAbsent(FrozenDefinition.of(occurrence), occurrence);
				continue;
			}
			windows.add(new Window(Source.UNVERIFIED, null, row.windowStart(), row.windowEnd()));
			gaps.add("已接班凭证班次待核，交接单主键：" + row.id());
		}
		Map<String, Integer> byCode = new HashMap<>();
		Map<RuleDay, Integer> byRule = new HashMap<>();
		for (FrozenDefinition key : definitions.keySet()) {
			byCode.merge(key.code(), 1, Integer::sum);
			byRule.merge(key.day(), 1, Integer::sum);
		}
		definitions.forEach((key, occurrence) -> {
			Source source = Source.FROZEN_HANDOVER;
			if (byCode.get(key.code()) > 1 || byRule.get(key.day()) > 1) {
				source = Source.UNVERIFIED;
				gaps.add("同一已接班次存有不一致窗口或原规则：" + key.code());
			}
			windows.add(Window.dated(source, occurrence));
		});
		return new FrozenKeys(Set.copyOf(byCode.keySet()), Set.copyOf(byRule.keySet()));
	}

	/** 复核数据库已校验过摘要的快照业务形状，且只使用已交出的源班次。 */
	private MdmShiftOccurrence frozenOccurrence(long tenant, String factory, FormalShiftWindow row) {
		if (row.evidence() == null) {
			return null;
		}
		try {
			JsonNode metadata = JSON.readTree(row.evidence());
			if (!"FORMAL_SHIFT_HANDOVER_V3".equals(text(metadata, "contract"))
					|| !Long.toString(tenant).equals(text(metadata, "tenantId"))
					|| !factory.equals(text(metadata, "factoryCode"))) {
				return null;
			}
			JsonNode shift = metadata.path("sourceShift");
			String ruleId = text(shift, "masterId");
			String ruleCode = text(shift, "code");
			LocalDate date = LocalDate.parse(text(shift, "date"));
			LocalDateTime start = LocalDateTime.parse(text(shift, "start"));
			LocalDateTime end = LocalDateTime.parse(text(shift, "end"));
			if (!(ruleId + ":" + date).equals(text(shift, "occurrenceId"))
					|| !start.equals(row.windowStart()) || !end.equals(row.windowEnd())) {
				return null;
			}
			return new MdmShiftOccurrence(Long.toString(tenant), factory, ruleId, ruleCode,
					SHIFT_DATE_CODE.format(date) + ruleCode, text(shift, "name"), date, start, end);
		} catch (JsonProcessingException | DateTimeParseException | IllegalArgumentException failure) {
			return null;
		}
	}

	private static String text(JsonNode source, String field) {
		String value = source.path(field).textValue();
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("班次凭证缺少原始字段 " + field);
		}
		return value;
	}

	/** 仅以当前工厂启用规则及明确标为上班的日历日作参考，不从工作日推断法定或历史班次。 */
	private void readReferences(long tenant, String factory, LocalDateTime start, LocalDateTime end, LocalDate first,
			LocalDate last, FrozenKeys frozen, List<Window> windows, Set<String> gaps) {
		List<MdmClassesEntity> rules;
		List<MdmCalendarEntity> days;
		try {
			var ruleReply = classes.listActive();
			var dayReply = calendar.listByRange(first, last);
			if (ruleReply == null || ruleReply.getCode() != 0 || ruleReply.getData() == null || dayReply == null
					|| dayReply.getCode() != 0 || dayReply.getData() == null) {
				gaps.add("MDM 工作日历或当前工厂班次读取失败，保留可核的已接班窗口。");
				return;
			}
			rules = ruleReply.getData().stream().filter(rule -> rule != null && Objects.equals(rule.getTenantId(), tenant)
					&& factory.equals(rule.getFactoryCode()) && Boolean.TRUE.equals(rule.getStatus())).toList();
			days = dayReply.getData();
		} catch (RuntimeException failure) {
			gaps.add("MDM 工作日历或当前工厂班次读取失败，保留可核的已接班窗口。");
			return;
		}
		if (rules.isEmpty()) {
			gaps.add("当前工厂没有启用的班次规则。");
			return;
		}
		if (rules.size() > 200 || days.size() > 2000) {
			gaps.add("班次规则或日历数据超过读取范围，请核对主数据或缩小时间范围。");
			return;
		}
		if (!rulesAreComplete(rules, first)) {
			gaps.add("当前工厂班次规则存在重复编码、重复主键或缺少完整时间，现行班历参考待核。");
			return;
		}
		Map<LocalDate, String> statuses = calendarStatuses(tenant, first, last, days);
		int missing = 0;
		for (LocalDate date = first; !date.isAfter(last); date = date.plusDays(1)) {
			String status = statuses.get(date);
			if (!"0".equals(status) && !"1".equals(status)) {
				missing++;
				continue;
			}
			if ("1".equals(status)) {
				continue;
			}
			for (MdmClassesEntity rule : rules) {
				MdmShiftOccurrence occurrence = MdmShiftOccurrence.from(rule, date);
				if (!frozen.covers(occurrence) && occurrence.windowStart().isBefore(end)
						&& occurrence.windowEnd().isAfter(start)) {
					if (windows.size() >= MAX_WINDOWS) {
						throw new CheckedException("班次窗口超过5000个，请缩小工时查询范围");
					}
					windows.add(Window.dated(Source.CALENDAR_REFERENCE, occurrence));
				}
			}
		}
		if (missing > 0) {
			gaps.add("含前一班次所属日的日历范围内有 " + missing + " 天缺工作日记录或记录不唯一。");
		}
	}

	private boolean rulesAreComplete(List<MdmClassesEntity> rules, LocalDate date) {
		Set<String> codes = new HashSet<>();
		Set<String> ids = new HashSet<>();
		try {
			for (MdmClassesEntity rule : rules) {
				var occurrence = MdmShiftOccurrence.from(rule, date);
				if (!codes.add(occurrence.ruleCode()) || !ids.add(occurrence.ruleId())) {
					return false;
				}
			}
			return true;
		} catch (IllegalArgumentException failure) {
			return false;
		}
	}

	private Map<LocalDate, String> calendarStatuses(long tenant, LocalDate first, LocalDate last,
			List<MdmCalendarEntity> days) {
		Map<LocalDate, String> statuses = new HashMap<>();
		for (MdmCalendarEntity day : days) {
			if (day == null || !Objects.equals(day.getTenantId(), tenant) || day.getTime() == null
					|| day.getTime().isBefore(first) || day.getTime().isAfter(last)) {
				continue;
			}
			String status = Objects.toString(day.getStatus(), "");
			statuses.merge(day.getTime(), status, (previous, current) -> "");
		}
		return statuses;
	}
}
