package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.Bucket;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.Row;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.Totals;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.Transfer;
import com.kitex.mom.qms.mapper.QmsTerminalQualityDispositionMapper.Disposition;
import com.kitex.mom.qms.mapper.QmsTerminalQualityPartialDispositionMapper.Portion;
import com.kitex.mom.qms.mapper.QmsTerminalQualityScopeMapper.OriginGap;
import com.kitex.mom.qms.mapper.QmsTerminalQualityStageMapper.Fact;
import com.kitex.mom.qms.mapper.QmsTerminalQualityTransferMapper.OriginalInbound;
import com.kitex.mom.qms.mapper.QmsTerminalQualityVerdictMapper.Verdict;
import com.kitex.mom.qms.service.impl.QmsTerminalFinalQualityService.Evidence;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** 对同一末序有限范围内的原实物执行一次互斥分类，保持最终质量份额与有效分母守恒。 */
final class QmsTerminalQualitySummary {

	private static final Set<String> PROVEN_ORIGINS = Set.of("INSPECTION", "EXEMPT", "PENDING", "DIRECT_NG");
	private static final Set<String> PIECE_MODES = Set.of("ONE_CODE", "PACKAGE_ONE_CODE");
	private static final Set<String> SOURCE_KINDS = Set.of("REPORT", "NG");
	private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final String AMBIGUOUS_EVIDENCE = "原实物存在多个质量或处置凭证，须核对是否为同一份额";

	private final String unit;
	private final boolean originsRead;
	private final boolean terminalInspectionExempt;
	private final EnumMap<Status, BigDecimal> quantities = new EnumMap<>(Status.class);
	private final EnumSet<Status> unknownQuantities = EnumSet.noneOf(Status.class);
	private final Set<SourceKey> keys = new HashSet<>();
	private boolean totalKnown;
	private BigDecimal declared = BigDecimal.ZERO;
	private int effectiveCount;
	private int unresolvedCount;

	QmsTerminalQualitySummary(String unit, boolean incompleteScope, boolean originsRead, boolean terminalInspectionExempt) {
		this.unit = unit;
		this.totalKnown = !incompleteScope;
		this.originsRead = originsRead;
		this.terminalInspectionExempt = terminalInspectionExempt;
	}

	/** 首判读口径只用来确认原件，不把首判通过数用于最终率。 */
	static boolean provenOrigin(QmsReportedFirstPassDTO.Row row) {
		return PROVEN_ORIGINS.contains(row.state());
	}

	/** 单件和包装逐件沿规范件码核实，包装数量沿原数量份额核实。 */
	static boolean serialMode(String mode) {
		return mode != null && PIECE_MODES.contains(mode);
	}

	/** 可分割的实物只在直报不良原身份成立时核部分处置。 */
	static boolean partialOriginCandidate(QmsReportedFirstPassDTO.Row row) {
		return "NG".equals(row.sourceKind()) && "QUANTITY".equals(row.mode())
					&& ("DIRECT_NG".equals(row.state()) || "DIRECT_NG_UNMATCHED".equals(row.state()));
	}

	/** 实际终止处置或返工优先解释当前原件。当代原检验仅用于仍留在原正常质量链的份额。 */
	Row classify(QmsReportedFirstPassDTO.Row row, Evidence evidence, List<QmsReportedFirstPassDTO.Row> sources) {
		trackIdentity(row.sourceKind(), row.reportId());
		BigDecimal original = row.quantity() == null ? null : new BigDecimal(row.quantity());
		BigDecimal sameUnit = unit.equals(row.unit()) ? original : null;
		List<Bucket> buckets = classifyBuckets(row, sameUnit, evidence, uniquePiece(row, sources));
		add(buckets, sameUnit);
		Bucket first = buckets.get(0);
		String state = buckets.stream().allMatch(bucket -> first.state().equals(bucket.state())) ? first.state() : "MIXED";
		String reason = buckets.size() == 1 ? first.reason() : "已按同一原实物核对各笔处置及余额";
		return new Row(row.sourceKind(), row.reportId(), row.requestId(), row.arrangeCode(), row.reportedAt(),
					row.mode(), row.identifier(), row.packageIdentifier(), row.unit(), amount(original), state, reason,
					buckets.stream().filter(bucket -> bucket.quantity() != null).toList(), inbound(row, evidence),
					"REPORT".equals(row.sourceKind()) ? evidence.stages().trace().get(row.reportId()) : null);
	}

	private List<Bucket> classifyBuckets(QmsReportedFirstPassDTO.Row row, BigDecimal quantity, Evidence evidence,
				boolean uniquePiece) {
		if ("EXCLUDED".equals(row.state())) {
			return List.of(simple(Status.EXCLUDED, quantity, row.reason()));
		}
		if (!positive(quantity) || !uniquePiece) {
			String reason = uniquePiece ? Objects.toString(row.reason(), "原身份、单位或有效实物量待核")
						: "同一规范单件码对应多个有效候选原报工";
			totalKnown = false;
			return List.of(simple(Status.UNVERIFIED, quantity, reason));
		}
		boolean proven = provenOrigin(row);
		if (partialOriginCandidate(row) && evidence.dispositionAvailable()) {
			var portions = evidence.partialDispositions().getOrDefault(row.reportId(), List.of());
			if (!portions.isEmpty()) {
				List<Bucket> parts = partialBuckets(row.reportId(), quantity, portions, evidence.showDispositionReferences());
				if (proven || (!parts.isEmpty() && portions.get(0).soleTerminalOutput())) {
					var whole = originDispositions(row, evidence);
					if (parts.isEmpty() || whole.size() > 1
							|| whole.stream().anyMatch(fact -> evidenceState(fact.state()).closed())) {
						return List.of(simple(Status.UNVERIFIED, quantity, "同一隔离原量的分段、余额或整份结案证据不一致"));
					}
					return parts;
				}
			}
		}
		if (!proven) {
			totalKnown = false;
			return List.of(simple(Status.UNVERIFIED, quantity, Objects.toString(row.reason(), "原身份或有效实物量待核")));
		}
		return decide(row, quantity, evidence);
	}

	/** 已关区间从零向前连续推进，完整原量仅由该单已关段及隔离根余额构成。 */
	private static List<Bucket> partialBuckets(String reportId, BigDecimal original, List<Portion> portions,
				boolean showReferences) {
		Portion first = portions.get(0);
		BigDecimal isolated = first.isolatedBalance();
		BigDecimal reserved = first.reservedBalance();
		if (!positiveId(first.caseId()) || !positiveId(first.rootStockId()) || isolated == null || reserved == null
					|| isolated.signum() < 0 || isolated.compareTo(original) >= 0
					|| reserved.signum() < 0 || reserved.compareTo(isolated) > 0) {
			return List.of();
		}
		var result = new ArrayList<Bucket>(portions.size() + 1);
		var receipts = new HashSet<String>();
		BigDecimal end = BigDecimal.ZERO;
		for (Portion portion : portions) {
			Status state = evidenceState(portion.state());
			String execution = portion.dispositionReceiptId();
			String verification = portion.verificationReceiptId();
			if (!reportId.equals(portion.reportId()) || !first.caseId().equals(portion.caseId())
						|| !first.rootStockId().equals(portion.rootStockId())
						|| first.soleTerminalOutput() != portion.soleTerminalOutput()
						|| !equalQuantity(isolated, portion.isolatedBalance()) || !equalQuantity(reserved, portion.reservedBalance())
						|| (state != Status.FINAL_REJECTED && state != Status.EXCEPTION_ACCEPTED)
						|| !positive(portion.quantity()) || portion.quantity().compareTo(original) >= 0
						|| !equalQuantity(end, portion.rangeStart()) || !equalQuantity(end.add(portion.quantity()), portion.rangeEnd())
						|| portion.rangeEnd().compareTo(original) > 0 || !positiveId(execution) || !positiveId(verification)
						|| !receipts.add(execution) || !receipts.add(verification)) {
				return List.of();
			}
			end = portion.rangeEnd();
			result.add(new Bucket(state.name(), amount(portion.quantity()), portion.reason(), null, null, null, null,
						showReferences ? execution : null, showReferences ? verification : null));
		}
		if (!equalQuantity(original, end.add(isolated))) {
			return List.of();
		}
		if (positive(isolated)) {
			result.add(simple(Status.PENDING, isolated, "原隔离余量待处置或独立复核"));
		}
		return List.copyOf(result);
	}

	/** 原件可能属于所选末序或时段，但其当前关联无法核定。已知声明量可展示，严格分母不据此推算。 */
	Row unlocated(OriginGap row) {
		trackIdentity(row.sourceKind(), row.reportId());
		BigDecimal sameUnit = unit.equals(row.unit()) ? row.quantity() : null;
		Bucket bucket = simple(Status.UNVERIFIED, sameUnit, row.reason());
		add(List.of(bucket), sameUnit);
		String timestamp = row.reportedAt() == null ? null : DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(row.reportedAt());
		return new Row(row.sourceKind(), row.reportId(), row.requestId(), row.arrangeCode(), timestamp, row.mode(), null,
					null, row.unit(), nonNegativeAmount(row.quantity()), bucket.state(), bucket.reason(), withKnownAmount(bucket), null, null);
	}

	/** 整份处置或返工仍优先于原检验链，普通检验的分次放行仅划分仍归该链的原量。 */
	private List<Bucket> decide(QmsReportedFirstPassDTO.Row row, BigDecimal quantity, Evidence evidence) {
		if (!evidence.dispositionAvailable()) {
			return List.of(simple(Status.UNVERIFIED, quantity, "处置和返工原账暂不可读取，当前有效结论待核"));
		}
		var dispositions = originDispositions(row, evidence);
		if (dispositions.size() > 1) {
			return List.of(simple(Status.UNVERIFIED, quantity, AMBIGUOUS_EVIDENCE));
		}
		if (!dispositions.isEmpty()) {
			return List.of(disposition(dispositions.get(0), quantity, evidence));
		}
		if ("NG".equals(row.sourceKind())) {
			return List.of(simple(Status.PENDING, quantity, "原直报不良尚无已生效的终止处置或同份额复检凭证"));
		}
		// 报工免检凭证只证明当笔原量，与冻结末序明确不应检共同成立时才列作例外接收。
		if (terminalInspectionExempt && "EXEMPT".equals(row.state())) {
			return List.of(simple(Status.EXCEPTION_ACCEPTED, quantity, "冻结末序明确免检，原报工免检量已核对"));
		}
		Verdict wholeStage = evidence.stages().wholeVerdicts().get(row.reportId());
		var releases = evidence.stages().partialReleases().get(row.reportId());
		if (releases != null) {
			if (releases.size() != 1 || wholeStage != null) {
				return List.of(simple(Status.UNVERIFIED, quantity, AMBIGUOUS_EVIDENCE));
			}
			var buckets = dispositionReleaseBuckets(releases.get(0), quantity, evidence);
			return buckets.isEmpty()
					? List.of(simple(Status.UNVERIFIED, quantity, "原检验处置回执身份或各份额数量待核"))
					: buckets;
		}
		if (wholeStage != null) {
			return List.of(verdict(wholeStage, quantity, evidence));
		}
		return List.of(originalVerdict(row, quantity, evidence));
	}

	/** 原检验处置只有核实当前 MES 应用，并且各有效回执和原量两个余额守恒，才形成例外接收。 */
	private static List<Bucket> dispositionReleaseBuckets(Fact fact, BigDecimal original, Evidence evidence) {
		BigDecimal pending = fact.dispositionPending();
		BigDecimal rejected = fact.dispositionRejected();
		if (fact.releasedParts() == null || pending == null || pending.signum() < 0 || rejected == null || rejected.signum() < 0
					|| fact.stageIssue() != null || !"APPLIED".equals(fact.state())
					|| !("DISPOSITION".equals(fact.eventType()) || "DISP_RETURN".equals(fact.eventType()))
					|| !positiveId(fact.taskId()) || !positiveId(fact.eventId()) || !positiveId(fact.applicationId())) {
			return List.of();
		}
		JsonNode parts;
		try {
			parts = QmsInspectionBasisJson.read(fact.releasedParts(), JsonNode.class);
		} catch (CheckedException malformed) {
			return List.of();
		}
		if (parts == null || !parts.isArray()) {
			return List.of();
		}
		var buckets = new ArrayList<Bucket>(parts.size() + 2);
		var receipts = new HashSet<String>();
		var events = new HashSet<String>();
		BigDecimal total = pending.add(rejected);
		for (JsonNode part : parts) {
			String receipt = part.path("receiptId").textValue();
			String event = part.path("eventId").textValue();
			String quantity = part.path("quantity").textValue();
			String kind = part.path("kind").textValue();
			if (!positiveId(receipt) || !positiveId(event) || !receipts.add(receipt) || !events.add(event)
						|| quantity == null || quantity.length() > 100 || !DECIMAL.matcher(quantity).matches()
						|| !("RELEASE".equals(kind) || "CONCESSION".equals(kind))) {
				return List.of();
			}
			BigDecimal released = new BigDecimal(quantity);
			total = total.add(released);
			if (!positive(released) || total.compareTo(original) > 0) {
				return List.of();
			}
			String reason = "RELEASE".equals(kind) ? "原检验处置放行已实际生效" : "原检验让步接收已实际生效";
			buckets.add(new Bucket(Status.EXCEPTION_ACCEPTED.name(), amount(released), reason, fact.taskId(),
						evidence.showInspectionHistory() ? event : null, null, null,
						evidence.showDispositionReferences() ? receipt : null, null));
		}
		if (!equalQuantity(original, total)) {
			return List.of();
		}
		if (positive(pending)) {
			String reason = parts.isEmpty() ? "原检验放行已全部退回，余量仍待检验" : "原报工余量仍待检验";
			buckets.add(simple(Status.PENDING, pending, reason));
		}
		// 检验结论为不合格的余额还要等同份额实际处置，归入待定量并保留本身的原因。
		if (positive(rejected)) {
			buckets.add(simple(Status.PENDING, rejected, "原检验不合格余量仍待处置"));
		}
		return List.copyOf(buckets);
	}

	/** 缺跨阶段独立凭证时，沿用既有的数量或逐件原正式检验应用。 */
	private Bucket originalVerdict(QmsReportedFirstPassDTO.Row row, BigDecimal quantity, Evidence evidence) {
		if (!evidence.inspection().availableFor(row.mode())) {
			return simple(Status.UNVERIFIED, quantity, "正式检验应用原件暂不可读取");
		}
		var verdicts = evidence.inspection().verdicts().stream().filter(fact -> row.reportId().equals(fact.reportId())).limit(2).toList();
		if (verdicts.size() > 1) {
			return simple(Status.UNVERIFIED, quantity, AMBIGUOUS_EVIDENCE);
		}
		if (verdicts.isEmpty()) {
			return simple(Status.UNVERIFIED, quantity, "无同份额的终局质量原件，请核对冻结应检阶段和检验实际生效记录");
		}
		return verdict(verdicts.get(0), quantity, evidence);
	}

	private static List<Disposition> originDispositions(QmsReportedFirstPassDTO.Row row, Evidence evidence) {
		return evidence.dispositions().stream().filter(fact -> row.reportId().equals(fact.reportId())
					&& row.sourceKind().equals(fact.sourceKind())).limit(2).toList();
	}

	private Bucket disposition(Disposition fact, BigDecimal quantity, Evidence evidence) {
		Status state = evidenceState(fact.state());
		if (state.closed() && !equalQuantity(quantity, fact.quantity())) {
			return simple(Status.UNVERIFIED, quantity, "原处置或返工数量无法覆盖该笔实物份额");
		}
		// 原案的独立处置核验与当前轮返工的正式复检各有自己的终局凭证。
		boolean verifiedDisposition = fact.dispositionReceiptId() != null && fact.verificationReceiptId() != null;
		boolean completedReinspection = fact.qualityEventId() != null && fact.reworkReportId() != null;
		boolean missingClosure = switch (state) {
			case FINAL_REJECTED -> !verifiedDisposition;
			case QUALIFIED -> !completedReinspection;
			case EXCEPTION_ACCEPTED -> !verifiedDisposition && !completedReinspection;
			default -> false;
		};
		if (missingClosure) {
			return simple(Status.UNVERIFIED, quantity, "结论缺少原正式结果或实际处置核验回执");
		}
		return new Bucket(state.name(), amount(quantity), fact.reason(), null,
					evidence.showInspectionHistory() ? fact.qualityEventId() : null, fact.reworkReportId(), fact.completionVersion(),
					evidence.showDispositionReferences() ? fact.dispositionReceiptId() : null,
					evidence.showDispositionReferences() ? fact.verificationReceiptId() : null);
	}

	private Bucket verdict(Verdict fact, BigDecimal quantity, Evidence evidence) {
		Status state = evidenceState(fact.state());
		if (state == Status.FINAL_REJECTED || !unit.equals(fact.unit()) || state.closed() && !equalQuantity(quantity, fact.quantity())) {
			return simple(Status.UNVERIFIED, quantity, "检验回执与原报工单位、份额或终局状态不一致");
		}
		if (state.closed() && (fact.inspectionTaskId() == null || fact.inspectionEventId() == null
					|| fact.mesApplicationId() == null)) {
			return simple(Status.UNVERIFIED, quantity, "最终放行缺少同一原检验结果与 MES 应用回执");
		}
		return new Bucket(state.name(), amount(quantity), fact.issue(), fact.inspectionTaskId(),
					evidence.showInspectionHistory() ? fact.inspectionEventId() : null, null, null, null, null);
	}

	private static Status evidenceState(String state) {
		return switch (Objects.toString(state, "")) {
			case "QUALIFIED" -> Status.QUALIFIED;
			case "FINAL_REJECTED" -> Status.FINAL_REJECTED;
			case "EXCEPTION_ACCEPTED" -> Status.EXCEPTION_ACCEPTED;
			case "PENDING" -> Status.PENDING;
			default -> Status.UNVERIFIED;
		};
	}

	private static Transfer inbound(QmsReportedFirstPassDTO.Row row, Evidence evidence) {
		if (!evidence.transferAvailable() || !"REPORT".equals(row.sourceKind())) {
			return null;
		}
		List<OriginalInbound> candidates = evidence.inbounds().stream().filter(fact -> row.reportId().equals(fact.reportId()))
					.limit(2).toList();
		if (candidates.size() != 1) {
			return new Transfer("UNVERIFIED", null, null, null, null, null, "未取得唯一原线边库记账凭证");
		}
		var fact = candidates.get(0);
		if ("VERIFIED".equals(fact.state()) && Objects.equals(row.unit(), fact.unit()) && positive(fact.quantity())
					&& fact.reportBirthId() != null && fact.stockId() != null && fact.flowId() != null && fact.movedAt() != null) {
			return new Transfer("VERIFIED", amount(fact.quantity()), fact.reportBirthId(), fact.stockId(), fact.flowId(),
						DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(fact.movedAt()), null);
		}
		return new Transfer("PENDING".equals(fact.state()) ? "PENDING" : "UNVERIFIED", null, fact.reportBirthId(),
					null, null, null, fact.issue());
	}

	/** 同时出现同件候选时，串码或不同表的主键重合都不足以选中实际原件。 */
	private static boolean uniquePiece(QmsReportedFirstPassDTO.Row row, List<QmsReportedFirstPassDTO.Row> sources) {
		if (!serialMode(row.mode()) || row.identifier() == null) {
			return true;
		}
		return sources.stream().filter(other -> serialMode(other.mode())
					&& !"EXCLUDED".equals(other.state()) && row.identifier().equals(other.identifier())).limit(2).count() == 1;
	}

	private void trackIdentity(String kind, String id) {
		require(kind != null && SOURCE_KINDS.contains(kind) && id != null && !id.isEmpty() && id.charAt(0) >= '1'
					&& id.charAt(0) <= '9' && keys.add(new SourceKey(kind, id)),
					"原报工和待核来源存在重复或错误身份，无法核定统计总体");
	}

	/** 分桶累计实际量，声明、有效笔数及未闭合笔数始终只按原件累计。 */
	private void add(List<Bucket> buckets, BigDecimal original) {
		boolean effective = false;
		boolean unresolved = false;
		for (Bucket bucket : buckets) {
			Status state = Status.valueOf(bucket.state());
			if (bucket.quantity() != null) {
				BigDecimal part = new BigDecimal(bucket.quantity());
				if (positive(part)) {
					quantities.merge(state, part, BigDecimal::add);
				}
			} else if (original == null) {
				unknownQuantities.add(state);
			}
			if (state != Status.EXCLUDED) {
				effective = true;
				unresolved |= !state.closed();
			}
		}
		if (effective) {
			if (positive(original)) {
				declared = declared.add(original);
			}
			effectiveCount++;
			if (unresolved) {
				unresolvedCount++;
			}
		}
	}

	String state() {
		if (effectiveCount == 0) {
			return "EMPTY";
		}
		return totalKnown && unresolvedCount == 0 ? "READY" : "PARTIAL";
	}

	Totals totals() {
		BigDecimal qualified = count(Status.QUALIFIED);
		BigDecimal rejected = count(Status.FINAL_REJECTED);
		BigDecimal exceptions = count(Status.EXCEPTION_ACCEPTED);
		BigDecimal pending = count(Status.PENDING);
		BigDecimal unverified = count(Status.UNVERIFIED);
		String knownUnverified = knownAmount(Status.UNVERIFIED);
		String knownDeclared = declared.signum() == 0 && unknownQuantities.contains(Status.UNVERIFIED) ? null : amount(declared);
		if (!originsRead) {
			return new Totals(null, null, null, null, null, knownUnverified, null, knownDeclared, null, unresolvedCount);
		}
		BigDecimal total = qualified.add(rejected).add(exceptions).add(pending).add(unverified);
		// 待核量可能包含已确认总体而尚未收到结果的份额。未知分母及未闭合质量均不产生比例。
		BigDecimal rate = totalKnown && unresolvedCount == 0 && positive(total)
				? qualified.divide(total, 12, RoundingMode.HALF_UP) : null;
		return new Totals(totalKnown ? amount(total) : null, amount(qualified), amount(rejected), amount(exceptions),
					amount(pending), knownUnverified, knownAmount(Status.EXCLUDED), knownDeclared, amount(rate), unresolvedCount);
	}

	private BigDecimal count(Status state) {
		return quantities.getOrDefault(state, BigDecimal.ZERO);
	}

	private String knownAmount(Status state) {
		return unknownQuantities.contains(state) && !quantities.containsKey(state) ? null : amount(count(state));
	}

	private static Bucket simple(Status state, BigDecimal quantity, String reason) {
		return new Bucket(state.name(), nonNegativeAmount(quantity), reason, null, null, null, null, null, null);
	}

	private static List<Bucket> withKnownAmount(Bucket bucket) {
		return bucket.quantity() == null ? List.of() : List.of(bucket);
	}

	private static String nonNegativeAmount(BigDecimal quantity) {
		return quantity != null && quantity.signum() >= 0 ? amount(quantity) : null;
	}

	private static String amount(BigDecimal quantity) {
		return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
	}

	private static boolean positive(BigDecimal quantity) {
		return quantity != null && quantity.signum() > 0;
	}

	private static boolean positiveId(String value) {
		return value != null && POSITIVE_ID.matcher(value).matches()
					&& (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0);
	}

	private static boolean equalQuantity(BigDecimal expected, BigDecimal actual) {
		return actual != null && actual.compareTo(expected) == 0;
	}

	private enum Status {
		QUALIFIED, FINAL_REJECTED, EXCEPTION_ACCEPTED, PENDING, UNVERIFIED, EXCLUDED;

		boolean closed() {
			return this == QUALIFIED || this == FINAL_REJECTED || this == EXCEPTION_ACCEPTED;
		}
	}

	private record SourceKey(String kind, String id) {
	}
}
