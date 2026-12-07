package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Day;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Direction;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Evidence;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Kind;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Reason;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Row;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Scope;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Total;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.View;
import com.kitex.mom.qms.mapper.QmsProductionQualityLossMapper;
import com.kitex.mom.qms.mapper.QmsProductionQualityLossMapper.Fact;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 在同一授权工厂内按原动作发生日汇总质量损失。只使用已核实数量，不把不同阶段当作互斥产出。 */
@Service
@RequiredArgsConstructor
public class QmsProductionQualityLossService {

	private static final int MAX_FACTS = 5000;
	private static final Set<Integer> PAGE_SIZES = Set.of(10, 20, 50, 100);
	private static final Set<String> INSPECTION_BASES = Set.of("INSPECTION_PIECE", "INSPECTION_REPORT", "INSPECTION_TASK");
	private static final Set<String> REWORK_BASES = Set.of("REWORK_PIECE", "REWORK_BATCH", "REWORK_TASK");
	private static final Comparator<Bucket> BUCKET_ORDER = Comparator.comparing(Bucket::kind)
			.thenComparing(Bucket::unit);
	private static final String NO_QUANTITY = "未找到可核对的原实物量";

	private final QmsInspectionHistorySupport access;
	private final QmsProductionQualityLossMapper mapper;

	/**
	 * 保持原查询范围和分组，在同一数据库快照下核完整事实再分页。超过上限时要求收窄范围。
	 *
	 * @param input 包含起止日期及可选精确原件筛选
	 * @param page 从 1 起算的页码
	 * @param size 每页原件数
	 * @return 完整范围的分阶段、单位、日期和原因汇总，以及当前页原件
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View view(Scope input, int page, int size) {
		Scope scope = normalize(input, page, size);
		var factory = access.requireRead();
		var tenant = TenantContextHolder.getTenantId();
		var fromAt = (scope.occurredDay() == null ? scope.from() : scope.occurredDay()).atStartOfDay();
		var toAt = (scope.occurredDay() == null ? scope.to() : scope.occurredDay()).plusDays(1).atStartOfDay();
		var facts = load(tenant, factory, fromAt, toAt, scope);
		require(facts.size() <= MAX_FACTS, "原件超过 5000 笔，请缩短日期或按工单、工序、类别筛选");
		var totals = new Summary();
		var seen = new HashSet<FactKey>();
		for (Fact fact : facts) {
			require(fact.happenedAt() != null && !fact.happenedAt().isBefore(fromAt) && fact.happenedAt().isBefore(toAt)
						&& fact.kind() != null && fact.direction() != null && fact.source() != null
						&& fact.eventId() != null && fact.originalId() != null
						&& seen.add(new FactKey(fact.source(), fact.eventId(), fact.originalId(), fact.kind())),
					"原质量动作的时段、出处或唯一身份异常，请核对原账");
			require(matchesScope(fact, scope), "原质量动作超出所选工单、工序、班次、类别或原因范围");
			totals.add(fact);
		}

		int offset = (int) Math.min((long) (page - 1) * size, facts.size());
		var rows = facts.subList(offset, Math.min(offset + size, facts.size())).stream().map(this::row).toList();
		return new View(tenant.toString(), factory, scope, Instant.now().toString(), rows, facts.size(), page, size,
					totals.pending, totals.totals(), totals.days(), totals.reasons());
	}

	private Scope normalize(Scope input, int page, int size) {
		require(input != null && input.from() != null && input.to() != null, "请选择完整的质量发生日期");
		var span = ChronoUnit.DAYS.between(input.from(), input.to());
		require(span >= 0 && span < 31 && input.from().getYear() >= 1 && input.to().getYear() <= 9998,
				"发生日期按北京时间查询，两端均含，最长 31 天");
		require(page >= 1 && PAGE_SIZES.contains(size), "页码须为正数，分页量支持 10、20、50 或 100");
		LocalDate day = input.occurredDay();
		require(day == null || !day.isBefore(input.from()) && !day.isAfter(input.to()), "下钻日期须在原统计期间内");
		String reason = code(input.reasonCode());
		Boolean unclassified = Boolean.TRUE.equals(input.unclassified()) ? Boolean.TRUE : null;
		require(reason == null || unclassified == null, "请在原原因和未分类中选择一个范围");
		return new Scope(input.from(), input.to(), code(input.orderCode()), code(input.operationCode()),
					code(input.shiftCode()), input.kind(), reason, day, code(input.unit()), unclassified);
	}

	private String code(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		require(value.length() <= 100 && value.chars().noneMatch(Character::isISOControl), "统计筛选编码格式不合法");
		return value.strip();
	}

	private List<Fact> load(Long tenant, String factory, LocalDateTime from, LocalDateTime to, Scope scope) {
		try {
			Boolean pieceLoss = scope.kind() == null || scope.kind() == Kind.INSPECTION_NG ? mapper.pieceLossAvailable() : null;
			require(!Boolean.FALSE.equals(pieceLoss), "逐件工序检验不良缺少原件查询权限，请核对数据库授权");
			Boolean reworkLoss = scope.kind() == null || scope.kind() == Kind.REWORK ? mapper.reworkLossAvailable() : null;
			require(!Boolean.FALSE.equals(reworkLoss), "返工原件版本或查询授权不完整，请核对数据库升级");
			return mapper.facts(tenant, factory, from, to, scope.orderCode(), scope.operationCode(), scope.shiftCode(),
						scope.kind() == null ? null : scope.kind().name(), scope.reasonCode(), scope.unit(),
						Boolean.TRUE.equals(scope.unclassified()), Boolean.TRUE.equals(pieceLoss), Boolean.TRUE.equals(reworkLoss),
						MAX_FACTS + 1);
		} catch (DataAccessException unavailable) {
			throw new CheckedException("暂时无法核对生产质量原账，请重试或联系管理员核对来源表的读取权限", unavailable);
		}
	}

	private Row row(Fact fact) {
		boolean known = hasQuantity(fact);
		String issue = fact.issue();
		if (!known && issue == null) {
			issue = NO_QUANTITY;
		}
		return new Row(fact.source(), fact.originalId(), fact.eventId(), fact.kind(), fact.direction(),
					fact.happenedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), fact.orderCode(), fact.operationCode(),
					fact.shiftCode(), fact.materialCode(), fact.unit(), known ? decimal(fact.quantity()) : null,
					fact.reasonCode(), fact.reasonLabel(), fact.inspectionTaskId(), fact.ncrId(), fact.refNo(), issue, evidence(fact, known));
	}

	/** 原检验事件及本轮返工回执的索引各有用途，均须与原动作对应。 */
	private Evidence evidence(Fact fact, boolean knownQuantity) {
		boolean verifiedPieceReturn = "MES_REWORK_RETURN".equals(fact.source()) && knownQuantity;
		if (fact.evidence() == null) {
			require(!verifiedPieceReturn, "本轮返工退回审批原号缺失");
			return null;
		}
		var evidence = QmsInspectionBasisJson.read(fact.evidence(), Evidence.class);
		require(evidence != null && evidence.basis() != null, "原动作凭证结构不完整");
		if (fact.kind() == Kind.INSPECTION_NG) {
			require(INSPECTION_BASES.contains(evidence.basis()) && fact.inspectionTaskId() != null
						&& fact.eventId().equals(evidence.inspectionEventId()), "原检验判定凭证与所选动作不一致");
		} else {
			require(fact.kind() == Kind.REWORK && REWORK_BASES.contains(evidence.basis())
						&& (evidence.inspectionEventId() == null || fact.inspectionTaskId() != null)
						&& (evidence.reinspectionEventId() == null || evidence.reinspectionTaskId() != null),
						"本轮返工凭证与检验任务不一致");
			boolean pieceRework = "REWORK_PIECE".equals(evidence.basis());
			require(!verifiedPieceReturn || pieceRework, "本轮返工退回审批原号缺失");
			if (pieceRework) {
				require(fact.originalId().equals(evidence.reworkReportId()), "本轮返工原报工与所选动作不一致");
				// 待核退回可保留已经证明的完工原件，填有审批主键时仍须和实际动作一致。
				if (fact.direction() == Direction.REVERSE && (knownQuantity || evidence.returnRequestId() != null)) {
					require(fact.eventId().equals(evidence.returnRequestId()), "本轮返工退回审批原号不一致");
				}
			}
		}
		return evidence;
	}

	/** 防止来源分支扩展后绕过精确筛选，所有汇总只接受本次所选范围。 */
	private boolean matchesScope(Fact fact, Scope scope) {
		return (scope.orderCode() == null || scope.orderCode().equals(fact.orderCode()))
					&& (scope.operationCode() == null || scope.operationCode().equals(fact.operationCode()))
					&& (scope.shiftCode() == null || scope.shiftCode().equals(fact.shiftCode()))
					&& (scope.kind() == null || scope.kind() == fact.kind())
					&& (scope.reasonCode() == null || scope.reasonCode().equals(fact.reasonCode()))
					&& (scope.unit() == null || scope.unit().equals(fact.unit()))
					&& (!Boolean.TRUE.equals(scope.unclassified()) || fact.reasonCode() == null);
	}

	private static boolean hasQuantity(Fact fact) {
		return fact.issue() == null && fact.quantity() != null && fact.quantity().signum() > 0
					&& fact.unit() != null && !fact.unit().isBlank();
	}

	private static String decimal(BigDecimal quantity) {
		return quantity.stripTrailingZeros().toPlainString();
	}

	private record FactKey(String source, String eventId, String originalId, Kind kind) {
	}

	private record Bucket(Kind kind, String unit) {
	}

	private record Daily(LocalDate date, Bucket bucket) {
	}

	private record Cause(Bucket bucket, String code) {
	}

	/** 阶段和原单位参与每个统计键。正向和逆向分别累加，净量仅在同一统计键内相减。 */
	private static final class Summary {

		private final Map<Bucket, Balance> totals = new LinkedHashMap<>();
		private final Map<Daily, Balance> daily = new LinkedHashMap<>();
		private final Map<Cause, Balance> causes = new LinkedHashMap<>();
		private int pending;

		private void add(Fact fact) {
			if (!hasQuantity(fact)) {
				pending++;
				return;
			}
			var bucket = new Bucket(fact.kind(), fact.unit());
			var day = new Daily(fact.happenedAt().toLocalDate(), bucket);
			var cause = new Cause(bucket, fact.reasonCode());
			totals.computeIfAbsent(bucket, ignored -> new Balance()).add(fact);
			daily.computeIfAbsent(day, ignored -> new Balance()).add(fact);
			causes.computeIfAbsent(cause, ignored -> new Balance()).add(fact);
		}

		private List<Total> totals() {
			return totals.entrySet().stream().sorted(Map.Entry.comparingByKey(BUCKET_ORDER)).map(entry -> {
				var key = entry.getKey();
				var value = entry.getValue();
				return new Total(key.kind(), key.unit(), decimal(value.posted), decimal(value.reversed), decimal(value.net()));
			}).toList();
		}

		private List<Day> days() {
			var order = Comparator.comparing(Daily::date).thenComparing(Daily::bucket, BUCKET_ORDER);
			return daily.entrySet().stream().sorted(Map.Entry.comparingByKey(order)).map(entry -> {
				var key = entry.getKey();
				var value = entry.getValue();
				return new Day(key.date(), key.bucket().kind(), key.bucket().unit(),
							decimal(value.posted), decimal(value.reversed), decimal(value.net()));
			}).toList();
		}

		private List<Reason> reasons() {
			var order = Comparator.<Map.Entry<Cause, Balance>, Bucket>comparing(entry -> entry.getKey().bucket(), BUCKET_ORDER)
						.thenComparing(entry -> entry.getValue().net(), Comparator.reverseOrder())
						.thenComparing(entry -> entry.getKey().code(), Comparator.nullsLast(Comparator.naturalOrder()));
			return causes.entrySet().stream().sorted(order).map(entry -> {
				var key = entry.getKey();
				var value = entry.getValue();
				return new Reason(key.bucket().kind(), key.bucket().unit(), key.code(), key.code() == null ? null : value.label,
							decimal(value.posted), decimal(value.reversed), decimal(value.net()), value.count);
			}).toList();
		}
	}

	private static final class Balance {

		private BigDecimal posted = BigDecimal.ZERO;
		private BigDecimal reversed = BigDecimal.ZERO;
		private String label;
		private int count;

		private void add(Fact fact) {
			if (fact.direction() == Direction.POST) {
				posted = posted.add(fact.quantity());
			} else {
				reversed = reversed.add(fact.quantity());
			}
			if (label == null) {
				label = fact.reasonLabel();
			}
			count++;
		}

		private BigDecimal net() {
			return posted.subtract(reversed);
		}
	}
}
