package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesProductionPersonTimeDTO;
import com.kitex.mom.mes.dto.MesProductionPersonTimeDTO.Detail;
import com.kitex.mom.mes.dto.MesProductionPersonTimeDTO.Person;
import com.kitex.mom.mes.dto.MesProductionPersonTimeDTO.Shift;
import com.kitex.mom.mes.dto.MesProductionPersonTimeDTO.Summary;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Scope;
import com.kitex.mom.mes.dto.MesProductionTimeDTO;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Fact;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import com.kitex.mom.mes.service.impl.MesProductionShiftTimeCalculator.SelectedBucket;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 已授权复核岗位按真实人员和原申报对账。汇总与两种分页均取同一 MES 快照。 */
@Service
@RequiredArgsConstructor
public class MesProductionPersonTimeService {

	private static final String CONTRACT = "MES_PRODUCTION_PERSON_TIME_V1";
	private static final String UNVERIFIED = "IDENTITY_PENDING";

	private final MesProductionTimeService productionTime;
	private final MesProductionShiftCalendar calendar;

	/**
	 * 按原人员分别求准备和加工并集。选人只影响详情；选实际班次会限定完整统计时段。
	 *
	 * @param input 原工单、工序、派工及时间范围
	 * @param bucketKey 可选实际班次或其待核桶，沿原班次分段
	 * @param personKey 可选服务端人员组键
	 * @param personPage 人员页码，从一开始
	 * @param personSize 人员页大小，最多一百条
	 * @return 同范围的正式人员汇总及原申报证据
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesProductionPersonTimeDTO.Result statistics(Query input, String bucketKey, String personKey,
			int personPage, int personSize) {
		validateSelection(bucketKey, personKey, personPage, personSize);
		var snapshot = productionTime.capturePersonLabor(input);
		Query query = snapshot.query();
		long tenant = TenantContextHolder.getTenantId();
		LocalDateTime observed = snapshot.observedAt().truncatedTo(ChronoUnit.MICROS);
		var clock = new MesProductionTimeCalculator();
		var rows = clock.clipAndSort(query, snapshot.facts(), observed);
		var gaps = new ArrayList<String>();
		Shift shift = null;
		if (bucketKey != null) {
			var windows = calendar.resolve(tenant, snapshot.factory(), query.getStartTime(), query.getEndTime());
			var selected = new MesProductionShiftTimeCalculator().select(query, windows.windows(), rows, bucketKey);
			rows = selected.rows();
			shift = shift(selected);
			gaps.addAll(windows.gaps());
		}
		var report = report(rows, personKey, query, personPage, personSize);
		if (snapshot.orphaned() > 0) {
			gaps.add("原查询期间内有 " + snapshot.orphaned() + " 条同组织申报缺精确原派工关联，无法归入所选车间或班次。");
		}
		if (report.summary().identityPendingCount() > 0) {
			gaps.add("有 " + report.summary().identityPendingCount() + " 条申报缺原实名主键，可在身份待核中查看。");
		}
		return new MesProductionPersonTimeDTO.Result(CONTRACT, Long.toString(tenant), snapshot.factory(),
				Scope.from(query), MesProductionShiftTimeDTO.timeText(observed), bucketKey, shift, personKey,
				personPage, personSize, report.personTotal(), report.summary(), report.people(),
				report.selectedPerson(), report.details(), report.detailTotal(), List.copyOf(gaps));
	}

	private Shift shift(SelectedBucket selected) {
		var occurrence = selected.occurrence();
		return new Shift(selected.key(), selected.source(), occurrence == null ? null : occurrence.shiftDate(),
				occurrence == null ? null : occurrence.shiftCode(), occurrence == null ? null : occurrence.shiftName(),
				occurrence == null ? null : MesProductionShiftTimeDTO.timeText(occurrence.windowStart()),
				occurrence == null ? null : MesProductionShiftTimeDTO.timeText(occurrence.windowEnd()), selected.reason());
	}

	/** 原主键是人员归属依据。原账号、姓名变化只影响展示，缺主键的记录独立待核。 */
	private Report report(List<MesProductionTimeDTO.Detail> rows, String personKey, Query query, int page, int size) {
		Map<String, List<MesProductionTimeDTO.Detail>> groups = new LinkedHashMap<>();
		for (var row : rows) {
			String key = personKey(row.getFact());
			groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
		}
		List<Person> people = new ArrayList<>();
		Totals totals = Totals.EMPTY;
		Person selected = null;
		for (var entry : groups.entrySet()) {
			String key = entry.getKey();
			boolean verified = !UNVERIFIED.equals(key);
			var personRows = entry.getValue();
			Fact label = verified ? latestLabel(personRows) : null;
			Totals tally = tally(personRows, verified);
			totals = totals.plus(tally);
			var person = new Person(key, verified, verified ? key.substring("WORKER:".length()) : null,
					label == null ? null : label.getWorkerCode(), label == null ? null : label.getWorkerName(), tally.view());
			people.add(person);
			if (Objects.equals(key, personKey)) {
				selected = person;
			}
		}
		if (personKey != null && selected == null) {
			throw new CheckedException("已选人员申报发生变化，请刷新汇总后重新选择");
		}
		people.sort(Comparator.comparing(Person::verified).reversed()
				.thenComparing(person -> Objects.toString(person.workerCode(), ""))
				.thenComparing(Person::key));
		var sourceRows = personKey == null ? rows : groups.get(personKey);
		var evidence = page(sourceRows, query.getDetailPage(), query.getDetailSize()).stream()
				.map(this::detail)
				.toList();
		return new Report(totals.view(), page(people, page, size), people.size(), selected, evidence, sourceRows.size());
	}

	private Fact latestLabel(List<MesProductionTimeDTO.Detail> rows) {
		return rows.stream().map(MesProductionTimeDTO.Detail::getFact)
				.filter(fact -> present(fact.getWorkerCode()) || present(fact.getWorkerName()))
				.max(Comparator.comparing(Fact::getStartTime, Comparator.nullsFirst(Comparator.naturalOrder()))
						.thenComparing(Fact::getSourceId))
				.orElse(null);
	}

	private static boolean present(String value) {
		return value != null && !value.isBlank();
	}

	private String personKey(Fact fact) {
		String id = fact.getWorkerId();
		if (id == null || !id.matches("[1-9][0-9]{0,18}")) {
			return UNVERIFIED;
		}
		try {
			Long.parseLong(id);
			return "WORKER:" + id;
		} catch (NumberFormatException failure) {
			return UNVERIFIED;
		}
	}

	/** 两类各求并集，再以同一人的完整并集计算总计和分类重叠，不重复算同一秒。 */
	private Totals tally(List<MesProductionTimeDTO.Detail> rows, boolean verified) {
		Set<String> all = new HashSet<>();
		Set<String> counted = new HashSet<>();
		Set<String> voidPending = new HashSet<>();
		List<MesProductionTimeDTO.Detail> run = new ArrayList<>();
		List<MesProductionTimeDTO.Detail> setup = new ArrayList<>();
		List<MesProductionTimeDTO.Detail> effective = new ArrayList<>();
		for (var row : rows) {
			Fact fact = row.getFact();
			all.add(fact.getSourceId());
			if (!verified || !row.isIncluded() || !counts(fact.getState())) {
				continue;
			}
			counted.add(fact.getSourceId());
			if ("VOID_PENDING".equals(fact.getState())) {
				voidPending.add(fact.getSourceId());
			}
			effective.add(row);
			if ("SETUP_LABOR".equals(fact.getKind())) {
				setup.add(row);
			} else {
				run.add(row);
			}
		}
		Long runMicros = duration(run);
		Long setupMicros = duration(setup);
		Long effectiveMicros = duration(effective);
		Long overlap = effectiveMicros == null ? null
				: Math.addExact(Objects.requireNonNullElse(runMicros, 0L), Objects.requireNonNullElse(setupMicros, 0L))
						- effectiveMicros;
		return new Totals(runMicros, setupMicros, effectiveMicros, overlap, all.size(), voidPending.size(),
				all.size() - counted.size(), verified ? 0 : all.size());
	}

	private Long duration(List<MesProductionTimeDTO.Detail> rows) {
		return rows.isEmpty() ? null : MesProductionTimeCalculator.timelineMicros(rows);
	}

	private boolean counts(String state) {
		return "APPROVED".equals(state) || "VOID_PENDING".equals(state);
	}

	/** 显示裁剪原值。申请状态及实名资格共同决定区间能否计入人时。 */
	private Detail detail(MesProductionTimeDTO.Detail row) {
		Fact fact = row.getFact();
		String key = personKey(fact);
		boolean verified = !UNVERIFIED.equals(key);
		boolean effective = row.isIncluded() && verified && counts(fact.getState());
		List<String> issues = new ArrayList<>();
		if (!verified) {
			issues.add("缺原实名人员主键");
		}
		if (!counts(fact.getState())) {
			issues.add(switch (Objects.toString(fact.getState(), "")) {
				case "PENDING" -> "待复核";
				case "REJECTED" -> "已驳回";
				case "WITHDRAWN" -> "已撤回";
				case "VOIDED" -> "已作废";
				default -> "申报状态待核";
			});
		}
		if (row.getIssue() != null) {
			issues.add(row.getIssue());
		}
		return new Detail(key, fact, MesProductionShiftTimeDTO.timeText(fact.getStartTime()),
				MesProductionShiftTimeDTO.timeText(fact.getEndTime()), MesProductionShiftTimeDTO.timeText(row.getWindowStart()),
				MesProductionShiftTimeDTO.timeText(row.getWindowEnd()), row.getSeconds(), effective,
				issues.isEmpty() ? null : String.join("，", issues));
	}

	private <T> List<T> page(List<T> all, int page, int size) {
		long from = (long) (page - 1) * size;
		return from >= all.size() ? List.of() : List.copyOf(all.subList((int) from, (int) Math.min(all.size(), from + size)));
	}

	private void validateSelection(String bucketKey, String personKey, int page, int size) {
		if (bucketKey != null && (bucketKey.isBlank() || bucketKey.length() > 120
				|| bucketKey.chars().anyMatch(Character::isISOControl))) {
			throw new CheckedException("班次分组无效，请重新选择");
		}
		if (personKey != null && !UNVERIFIED.equals(personKey) && !personKey.matches("WORKER:[1-9][0-9]{0,18}")) {
			throw new CheckedException("人员分组无效，请重新选择");
		}
		if (page < 1 || page > 100000 || size < 1 || size > 100) {
			throw new CheckedException("人员页码无效，每页须在1至100条之间");
		}
	}

	private record Report(Summary summary, List<Person> people, int personTotal, Person selectedPerson,
						  List<Detail> details, int detailTotal) {
	}

	/** 用微秒累加已分别去重的个人统计，完整范围分页后仍保留该总量。 */
	private record Totals(Long run, Long setup, Long effective, Long overlap, int sources, int voidPending,
						  int notCounted, int identityPending) {

		static final Totals EMPTY = new Totals(null, null, null, null, 0, 0, 0, 0);

		Totals plus(Totals other) {
			return new Totals(sum(run, other.run), sum(setup, other.setup), sum(effective, other.effective),
					sum(overlap, other.overlap), sources + other.sources, voidPending + other.voidPending,
					notCounted + other.notCounted, identityPending + other.identityPending);
		}

		Summary view() {
			return new Summary(seconds(run), seconds(setup), seconds(effective), seconds(overlap),
					sources, voidPending, notCounted, identityPending);
		}

		private static Long sum(Long left, Long right) {
			if (left == null) {
				return right;
			}
			return right == null ? left : Math.addExact(left, right);
		}

		private static String seconds(Long micros) {
			return micros == null ? null : MesProductionTimeCalculator.seconds(micros);
		}
	}
}
