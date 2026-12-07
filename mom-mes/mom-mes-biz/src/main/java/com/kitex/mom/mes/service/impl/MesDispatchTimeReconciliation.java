package com.kitex.mom.mes.service.impl;

import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.mdm.dto.MdmProcedureLaborQuotaDTO;
import com.kitex.mom.mdm.support.MdmProcedureLaborQuota;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.DispatchReconciliation;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Fact;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.FrozenStandard;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.LaborQuotaLine;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.LaborQuotaReconciliation;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Metrics;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.OutputReconciliation;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.SetupReconciliation;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.SetupSegment;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.ThroughputReconciliation;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.mapper.MesDispatchHistoryMapper;
import com.kitex.mom.mes.mapper.MesDispatchTimeEvidenceMapper;
import com.kitex.mom.mes.mapper.MesDispatchTimeEvidenceMapper.Setup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** 在同一原工时快照核对正式准备、加工人时单耗及整派工报工速度。 */
@Component
@RequiredArgsConstructor
class MesDispatchTimeReconciliation {

	private static final int MAX_FACTS = 20000;
	private static final int MAX_DISPLAYED_SETUP_SEGMENTS = 200;

	private final MesDispatchTimeEvidenceMapper mapper;
	private final MesDispatchHistoryMapper history;
	private final PermissionService permissions;

	/**
	 * 在原对照的可重复读事务内执行。该派工已按实际组织、工单、工序和班次核实。
	 * 报工原件仍使用原报工查看授权，未授权不影响准备及原工时读取。
	 */
	DispatchReconciliation read(Long tenant, MesTaskArrangeEntity arrange, FrozenStandard adopted,
			MesProductionTimeService.Snapshot snapshot, Metrics actual) {
		String factory = snapshot.factory();
		boolean installed = mapper.setupLedgerInstalled();
		var sources = installed ? mapper.setups(tenant, factory, arrange.getId()) : List.<Setup>of();
		var preparation = installed
				? setup(sources, adopted, snapshot.query(), snapshot.observedAt())
				: setupPending(List.of(), "当前工厂尚无可核的正式准备段协议");
		var output = output(tenant, arrange, snapshot, actual);
		return new DispatchReconciliation(preparation, output,
				quota(tenant, arrange, adopted, snapshot, actual, sources, preparation, output),
				throughput(tenant, arrange, snapshot, output));
	}

	/**
	 * 有效正常报工和完整 RUN 均取整派工。暂停只用于核对时间链；人时及质量处置余额不进入速度分母。
	 */
	private ThroughputReconciliation throughput(Long tenant, MesTaskArrangeEntity arrange, MesProductionTimeService.Snapshot snapshot,
			OutputReconciliation output) {
		BigDecimal quantity = amount(output.quantity());
		if (!"VERIFIED".equals(output.state()) || quantity == null || !text(output.unit())) {
			return throughputPending(output.gap());
		}
		var runFacts = mapper.processingRuns(tenant, snapshot.factory(), arrange.getId());
		var pauseFacts = mapper.processingPauses(tenant, snapshot.factory(), arrange.getId());
		if (runFacts == null || pauseFacts == null || runFacts.size() + pauseFacts.size() > MAX_FACTS) {
			return throughputPending("派工原加工与暂停记录无法完整读取");
		}
		// 通用工时页按数据库观察时刻显示暂停，效率核算按同事务冻结的 RUN 开闭端点复核。
		var lifecycle = new ArrayList<>(runFacts);
		lifecycle.addAll(pauseFacts);
		lifecycle.sort(Comparator.comparing(Fact::getStartTime, Comparator.nullsFirst(Comparator.naturalOrder()))
				.thenComparing(Fact::getEndTime, Comparator.nullsFirst(Comparator.naturalOrder())));
		LocalDateTime cursor = arrange.getStartTime();
		Duration processing = Duration.ZERO;
		int runs = 0;
		for (Fact fact : lifecycle) {
			if (!validLifecycleInterval(fact, arrange, cursor)) {
				return throughputPending("原加工或暂停时间有缺口，请核对开工、暂停、复工及完工记录");
			}
			if ("RUN".equals(fact.getKind())) {
				processing = processing.plus(Duration.between(cursor, fact.getEndTime()));
				runs++;
			}
			cursor = fact.getEndTime();
		}
		if (!Objects.equals(cursor, arrange.getFinishTime()) || runs == 0 || processing.isZero()) {
			return throughputPending("缺少完整且大于零的净加工时间");
		}
		BigDecimal seconds = BigDecimal.valueOf(processing.getSeconds()).add(BigDecimal.valueOf(processing.getNano(), 9));
		BigDecimal perHour = quantity.multiply(BigDecimal.valueOf(3600)).divide(seconds, 8, RoundingMode.HALF_UP);
		BigDecimal perUnit = quantity.signum() == 0 ? null : seconds.divide(quantity, 8, RoundingMode.HALF_UP);
		return new ThroughputReconciliation(decimal(seconds), decimal(perHour), decimal(perUnit), runs, output.unit(),
				perUnit == null ? "有效报工量为零，单位加工时间不适用" : null);
	}

	/** 同一派工的原加工和原暂停须相接。作废、历史补录及不匹配的时刻不可补成生产时间。 */
	private boolean validLifecycleInterval(Fact fact, MesTaskArrangeEntity arrange, LocalDateTime cursor) {
		return cursor != null && Boolean.TRUE.equals(fact.getEligible()) && "CLOSED".equals(fact.getState())
				&& ("RUN".equals(fact.getKind()) && "RUN_SEGMENT".equals(fact.getSourceType())
					|| "PAUSE".equals(fact.getKind()) && "PAUSE_EVENT".equals(fact.getSourceType()))
				&& Objects.equals(fact.getTaskCode(), arrange.getTaskCode())
				&& Objects.equals(fact.getProduceTaskCode(), arrange.getProduceTaskCode())
				&& Objects.equals(fact.getArrangeCode(), arrange.getCode())
				&& cursor.equals(fact.getStartTime()) && fact.getEndTime() != null
				&& !fact.getEndTime().isBefore(cursor) && !fact.getEndTime().isAfter(arrange.getFinishTime());
	}

	private ThroughputReconciliation throughputPending(String gap) {
		return new ThroughputReconciliation(null, null, null, null, null, gap);
	}

	/** 部分区间只展示原准备段，不以截断后的历时与一次完整准备相比。 */
	private SetupReconciliation setup(List<Setup> sources, FrozenStandard adopted, Query query, LocalDateTime observedAt) {
		if (sources == null || sources.size() > MAX_FACTS) {
			return setupPending(List.of(), "原准备段无法完整读取，请沿派工核对");
		}
		var relevant = sources.stream().filter(source -> touches(source, query))
				.sorted(Comparator.comparing(Setup::startTime, Comparator.nullsFirst(Comparator.naturalOrder())))
				.toList();
		if (relevant.isEmpty()) {
			return setupPending(List.of(), "所选时段未记录正式准备段");
		}
		var displayed = relevant.stream().filter(source -> source.startTime() != null)
				.limit(MAX_DISPLAYED_SETUP_SEGMENTS)
				.map(source -> new SetupSegment(source.id(), source.startTime(), source.endTime(),
						verifiedCancellation(source, observedAt))).toList();
		LocalDateTime previousEnd = null;
		BigDecimal elapsed = BigDecimal.ZERO;
		var ids = new HashSet<String>();
		int completedCount = 0;
		for (var source : relevant) {
			if (!text(source.id()) || !ids.add(source.id())) {
				return setupPending(displayed, "准备段存在未结束或来源待核的记录");
			}
			// 正式取消保留原区间供核对，准备历时和发布定额按正常完成的原段比较。
			if (verifiedCancellation(source, observedAt)) {
				continue;
			}
			LocalDateTime start = source.startTime();
			LocalDateTime end = source.endTime();
			if (!source.eligible() || !"CLOSED".equals(source.state())
					|| start == null || end == null || !end.isAfter(start) || end.isAfter(observedAt)) {
				return setupPending(displayed, "准备段存在未结束或来源待核的记录");
			}
			if (start.isBefore(query.getStartTime()) || end.isAfter(query.getEndTime())) {
				return setupPending(displayed, "所选时段只覆盖部分准备过程，请扩大时间范围");
			}
			if (previousEnd != null && start.isBefore(previousEnd)) {
				return setupPending(displayed, "准备段发生重叠，请核对原开始及结束记录");
			}
			Duration duration = Duration.between(start, end);
			elapsed = elapsed.add(BigDecimal.valueOf(duration.getSeconds())).add(BigDecimal.valueOf(duration.getNano(), 9));
			previousEnd = end;
			completedCount++;
		}
		if (completedCount == 0) {
			return setupPending(displayed, "所选时段的准备段均已按原号取消，暂无已完成准备段");
		}
		BigDecimal standard = standardSeconds(adopted, "SETUP");
		if (standard == null) {
			return new SetupReconciliation(completedCount, decimal(elapsed), null, null,
					"本派工缺少可换算为秒的接收采用准备标准", displayed);
		}
		BigDecimal reference = standard.multiply(BigDecimal.valueOf(completedCount));
		return new SetupReconciliation(completedCount, decimal(elapsed), decimal(reference),
				decimal(elapsed.subtract(reference)), null, displayed);
	}

	private boolean verifiedCancellation(Setup source, LocalDateTime observedAt) {
		return source.verifiedCancellation() && source.endTime() != null && !source.endTime().isAfter(observedAt);
	}

	private boolean touches(Setup source, Query query) {
		var start = source.startTime();
		var end = source.endTime();
		return start == null || (start.isBefore(query.getEndTime())
				&& (end == null || end.isAfter(query.getStartTime())
						|| !end.isAfter(start) && !start.isBefore(query.getStartTime())));
	}

	/** 三种明确定义的历时单位可直接换算。原排程的工作日折算与单位默认值不参与核算。 */
	private BigDecimal standardSeconds(FrozenStandard adopted, String kind) {
		if (adopted == null || adopted.measures() == null) {
			return null;
		}
		var candidates = adopted.measures().stream().filter(row -> kind.equals(row.kind())).toList();
		if (candidates.size() != 1) {
			return null;
		}
		var measure = candidates.get(0);
		return "DECLARED".equals(measure.state()) ? MdmProcedureLaborQuota.seconds(amount(measure.value()), measure.unit()) : null;
	}

	/** 定额差只取已完工且完整覆盖的派工；准备和加工分别报告证据缺口。 */
	private LaborQuotaReconciliation quota(Long tenant, MesTaskArrangeEntity arrange, FrozenStandard adopted,
			MesProductionTimeService.Snapshot snapshot, Metrics actual, List<Setup> sources, SetupReconciliation setup,
			OutputReconciliation output) {
		if (adopted == null || adopted.laborQuota() == null) {
			return new LaborQuotaReconciliation(null, null, null, adopted == null
					? "本派工尚无可核验的工程标准采用凭证" : "本派工采用的工程版本未配置人工定额");
		}
		var policy = adopted.laborQuota();
		if (!completedWindow(arrange, snapshot)) {
			return new LaborQuotaReconciliation(policy, null, null, "请选择完整覆盖已完工派工的时间范围");
		}
		var preparation = policy.setupPeople() == null ? null
				: preparationQuota(tenant, arrange, adopted, snapshot, actual, sources, setup);
		return new LaborQuotaReconciliation(policy, preparation, processingQuota(adopted, output), null);
	}

	/** 所有正式准备段及对应实名批准人时都可复算后才比较，重复准备按发布选择计入基准。 */
	private LaborQuotaLine preparationQuota(Long tenant, MesTaskArrangeEntity arrange, FrozenStandard adopted,
			MesProductionTimeService.Snapshot snapshot, Metrics actual, List<Setup> sources, SetupReconciliation setup) {
		var comparable = setup.completedCount() == null ? List.<Setup>of()
				: sources.stream().filter(source -> !verifiedCancellation(source, snapshot.observedAt())).toList();
		if (setup.completedCount() == null || setup.completedCount() != comparable.size()) {
			return quotaLine(null, null, null, "次", "请完整覆盖全部原准备段，并核实未结束或不可用的记录");
		}
		BigDecimal duration = standardSeconds(adopted, "SETUP");
		if (duration == null || duration.signum() <= 0) {
			return quotaLine(null, null, null, "次", "采用版本的单次准备历时待核");
		}
		var policy = adopted.laborQuota();
		BigDecimal count = BigDecimal.valueOf("ONCE_PER_DISPATCH".equals(policy.setupRule()) ? 1 : setup.completedCount());
		BigDecimal standard = duration.multiply(BigDecimal.valueOf(policy.setupPeople())).multiply(count);
		var actualSeconds = amount(actual.getPreparationLaborSeconds());
		if (actualSeconds == null || snapshot.orphaned() > 0 || mapper.pendingLabor(tenant, snapshot.factory(), arrange.getId())
				|| !completePreparationLabor(snapshot.facts(), comparable)) {
			return quotaLine(null, standard, count, "次", "准备段的实名批准人时仍有缺项、待审或原段待核");
		}
		return quotaLine(actualSeconds, standard, count, "次", null);
	}

	private boolean completePreparationLabor(List<Fact> facts, List<Setup> sources) {
		var approved = facts.stream().filter(fact -> "SETUP_LABOR".equals(fact.getKind())).toList();
		if (approved.stream().anyMatch(fact -> !text(fact.getWorkerCode()) || !Boolean.TRUE.equals(fact.getEligible())
				|| !"APPROVED".equals(fact.getState()) || fact.getStartTime() == null || fact.getEndTime() == null
				|| !fact.getEndTime().isAfter(fact.getStartTime()))) {
			return false;
		}
		// 每次准备至少有一条原人时申报。工时事实的入账资格已核真实 segment_id，时间窗只用来确认每段都有证据。
		var intervals = approved.stream().sorted(Comparator.comparing(Fact::getStartTime)).toList();
		var ordered = sources.stream().sorted(Comparator.comparing(Setup::startTime)).toList();
		int index = 0;
		for (var segment : ordered) {
			if (index == intervals.size() || intervals.get(index).getStartTime().isBefore(segment.startTime())) {
				return false;
			}
			int first = index;
			while (index < intervals.size() && intervals.get(index).getStartTime().isBefore(segment.endTime())) {
				if (intervals.get(index).getEndTime().isAfter(segment.endTime())) {
					return false;
				}
				index++;
			}
			if (first == index) {
				return false;
			}
		}
		return index == intervals.size();
	}

	/** 加工按已放行的合格单位核定额，复检待判和工单位不同的账不出差值。 */
	private LaborQuotaLine processingQuota(FrozenStandard adopted, OutputReconciliation output) {
		BigDecimal quantity = amount(output.releasedQuantity());
		BigDecimal pending = amount(output.pendingQuantity());
		if (quantity == null || quantity.signum() <= 0 || pending == null || pending.signum() != 0) {
			return quotaLine(null, null, quantity, output.unit(),
					output.gap() == null ? "放行产出待核" : output.gap());
		}
		var basis = adopted.basis();
		BigDecimal batch = basis == null ? null : amount(basis.quantity());
		BigDecimal seconds = standardSeconds(adopted, "LABOR");
		if (batch == null || batch.signum() <= 0 || seconds == null || seconds.signum() <= 0
				|| !Objects.equals(output.unit(), basis.unit())) {
			return quotaLine(null, null, quantity, output.unit(), "工序定额的原计量单位须与放行单位一致");
		}
		BigDecimal peopleSeconds = seconds.multiply(BigDecimal.valueOf(adopted.laborQuota().runPeople()));
		BigDecimal standard = runAllowance(adopted.laborQuota(), peopleSeconds, batch, quantity);
		var actual = amount(output.approvedLaborSeconds());
		String gap = standard == null ? "已采用的活动基本批量或折算规则待核" : output.gap();
		return quotaLine(actual, standard, quantity, output.unit(), gap);
	}

	private BigDecimal runAllowance(MdmProcedureLaborQuotaDTO policy, BigDecimal peopleSeconds, BigDecimal batch, BigDecimal quantity) {
		return switch (policy.runBasis()) {
			case "PER_UNIT" -> batch.compareTo(BigDecimal.ONE) == 0 ? peopleSeconds.multiply(quantity) : null;
			case "PER_BASE_BATCH_PRORATED" -> peopleSeconds.multiply(quantity).divide(batch, 8, RoundingMode.HALF_UP);
			case "PER_BASE_BATCH_ROUND_UP" -> peopleSeconds.multiply(quantity.divide(batch, 0, RoundingMode.CEILING));
			default -> null;
		};
	}

	private LaborQuotaLine quotaLine(BigDecimal actual, BigDecimal standard, BigDecimal basis, String unit, String gap) {
		BigDecimal difference = actual == null || standard == null ? null : actual.subtract(standard);
		return new LaborQuotaLine(decimal(actual), decimal(standard), decimal(difference), decimal(basis), unit, gap);
	}

	/** 不把当日或某一班次的截取工时除以整张派工的完工数量。 */
	private OutputReconciliation output(Long tenant, MesTaskArrangeEntity arrange, MesProductionTimeService.Snapshot snapshot, Metrics actual) {
		if (!permissions.hasPermission("mesTaskReport:show")) {
			return outputPending("查看有效产出需要报工查看权限");
		}
		if (!completedWindow(arrange, snapshot)) {
			return outputPending("请选择完整覆盖已完工派工的起止时段");
		}
		String factory = snapshot.factory();
		Long arrangeId = arrange.getId();
		if (!mapper.outputSourceUnique(tenant, factory, arrangeId)) {
			return outputPending("工单、工序或派工编码的原报工归属待核");
		}
		var reports = mapper.outputs(tenant, factory, arrangeId);
		if (reports == null || reports.size() > MAX_FACTS) {
			return outputPending("派工原报工超出核对范围或无法完整读取");
		}
		Query query = snapshot.query();
		BigDecimal quantity = BigDecimal.ZERO;
		String unit = null;
		int count = 0;
		var ids = new HashSet<String>();
		for (var report : reports) {
			if ("ROUTE_RETURN".equals(report.kind())) {
				continue;
			}
			if (!"NORMAL".equals(report.kind()) || report.effectiveQuantity() == null || report.effectiveQuantity().signum() < 0
					|| !text(report.id()) || !ids.add(report.id()) || !text(report.unit())
					|| !text(arrange.getMatCode()) || !Objects.equals(arrange.getMatCode(), report.material())
					|| unit != null && !unit.equals(report.unit())) {
				return outputPending("原报工的物料、单位、产出类型或冲销余额待核");
			}
			if (report.reportTime() == null || report.reportTime().isAfter(snapshot.observedAt())
					|| report.reportTime().isBefore(query.getStartTime()) || !report.reportTime().isBefore(query.getEndTime())) {
				return outputPending("所选时段未覆盖全部原报工时间");
			}
			unit = report.unit();
			count++;
			quantity = quantity.add(report.effectiveQuantity());
		}
		if (count == 0) {
			return outputPending("没有可核的正常产出原报工");
		}
		var balance = qualityBalance(arrange, unit, quantity, count);
		if (balance == null) {
			return verifiedOutput(quantity, unit, arrange.getMatCode(), count, null, null, "原报工的质量数量尚未核平");
		}
		if (balance.pending().signum() > 0) {
			return verifiedOutput(quantity, unit, arrange.getMatCode(), count, balance, null, "存在待判产出，判定齐备后计算工时单耗");
		}
		if (balance.released().signum() == 0) {
			return verifiedOutput(quantity, unit, arrange.getMatCode(), count, balance, null, "已放行量为零，工时单耗不适用");
		}
		if (snapshot.orphaned() > 0 || mapper.pendingLabor(tenant, factory, arrangeId)) {
			return verifiedOutput(quantity, unit, arrange.getMatCode(), count, balance, null, "工时存在待审、待作废或原派工执行段待核的记录");
		}
		BigDecimal labor = amount(actual.getLaborSeconds());
		if (labor == null || labor.signum() == 0 || snapshot.facts().stream().anyMatch(fact -> invalidLabor(fact, arrange))) {
			return verifiedOutput(quantity, unit, arrange.getMatCode(), count, balance, null, "缺少可复算的实名批准加工人时");
		}
		return verifiedOutput(quantity, unit, arrange.getMatCode(), count, balance, labor, null);
	}

	/** 沿用原派工报工历史的放行核算，并用当前同窗全量原报工校验数量和笔数。 */
	private QualityBalance qualityBalance(MesTaskArrangeEntity arrange, String unit, BigDecimal quantity, int count) {
		var rows = history.reportTotals(arrange).stream().filter(row -> "NORMAL".equals(row.kind())).toList();
		if (rows.size() != 1) {
			return null;
		}
		var row = rows.get(0);
		var effective = amount(row.effectiveQuantity());
		var released = amount(row.releasedQuantity());
		var pending = amount(row.pendingQuantity());
		var rejected = amount(row.rejectedQuantity());
		if (row.count() != count || !Objects.equals(arrange.getMatCode(), row.materialCode()) || !Objects.equals(unit, row.unit())
				|| effective == null || effective.compareTo(quantity) != 0 || released == null || pending == null
				|| rejected == null || released.add(pending).add(rejected).compareTo(quantity) != 0) {
			return null;
		}
		return new QualityBalance(released, pending, rejected);
	}

	/** 工时明细已有独立统计口径。产出单耗额外要求参与计算的人员时间完整落在本派工执行期间。 */
	private boolean invalidLabor(Fact fact, MesTaskArrangeEntity arrange) {
		return "LABOR".equals(fact.getKind()) && (!text(fact.getWorkerCode()) || !Boolean.TRUE.equals(fact.getEligible())
				|| !"APPROVED".equals(fact.getState()) || fact.getStartTime() == null || fact.getEndTime() == null
				|| !fact.getEndTime().isAfter(fact.getStartTime()) || fact.getStartTime().isBefore(arrange.getStartTime())
				|| fact.getEndTime().isAfter(arrange.getFinishTime()));
	}

	private boolean completedWindow(MesTaskArrangeEntity arrange, MesProductionTimeService.Snapshot snapshot) {
		return "FINISH".equals(arrange.getStatus()) && arrange.getStartTime() != null && arrange.getFinishTime() != null
				&& arrange.getFinishTime().isAfter(arrange.getStartTime()) && !arrange.getFinishTime().isAfter(snapshot.observedAt())
				&& !arrange.getStartTime().isBefore(snapshot.query().getStartTime())
				&& !arrange.getFinishTime().isAfter(snapshot.query().getEndTime());
	}

	private SetupReconciliation setupPending(List<SetupSegment> segments, String gap) {
		return new SetupReconciliation(null, null, null, null, gap, segments);
	}

	private OutputReconciliation outputPending(String gap) {
		return new OutputReconciliation("PENDING", null, null, null, null, null, null, null, null, null, gap);
	}

	private OutputReconciliation verifiedOutput(BigDecimal quantity, String unit, String material, int count,
			QualityBalance balance, BigDecimal labor, String gap) {
		String perUnit = labor == null ? null : decimal(labor.divide(balance.released(), 8, RoundingMode.HALF_UP));
		return new OutputReconciliation("VERIFIED", decimal(quantity), balance == null ? null : decimal(balance.released()),
				balance == null ? null : decimal(balance.pending()), balance == null ? null : decimal(balance.rejected()),
				unit, material, decimal(labor), perUnit, count, gap);
	}

	private record QualityBalance(BigDecimal released, BigDecimal pending, BigDecimal rejected) {
	}

	private BigDecimal amount(String value) {
		return value != null && value.matches("[0-9]{1,24}(?:\\.[0-9]{1,9})?") ? new BigDecimal(value) : null;
	}

	private String decimal(BigDecimal number) {
		return number == null ? null : number.stripTrailingZeros().toPlainString();
	}

	private boolean text(String value) {
		return value != null && !value.isBlank();
	}
}
