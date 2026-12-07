package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.InspectionStage;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.Row;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.View;
import com.kitex.mom.qms.mapper.QmsTerminalQualityDispositionMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityDispositionMapper.Disposition;
import com.kitex.mom.qms.mapper.QmsTerminalQualityPartialDispositionMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityPartialDispositionMapper.Portion;
import com.kitex.mom.qms.mapper.QmsTerminalQualityScopeMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityScopeMapper.OriginGap;
import com.kitex.mom.qms.mapper.QmsTerminalQualityScopeMapper.Scope;
import com.kitex.mom.qms.mapper.QmsTerminalQualitySerialMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityStageMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityStageMapper.Fact;
import com.kitex.mom.qms.mapper.QmsTerminalQualityTransferMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityTransferMapper.OriginalInbound;
import com.kitex.mom.qms.mapper.QmsTerminalQualityVerdictMapper;
import com.kitex.mom.qms.mapper.QmsTerminalQualityVerdictMapper.Verdict;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 在同一只读快照核对末序实物、终局质量和 MES 初次线边库记账。 */
@Service
@RequiredArgsConstructor
public class QmsTerminalFinalQualityService {

	private static final int MAX_ROWS = 500;
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");

	private final QmsInspectionHistorySupport access;
	private final PermissionService permissions;
	private final QmsReportedFirstPassService originals;
	private final QmsTerminalQualityScopeMapper scopes;
	private final QmsTerminalQualityDispositionMapper dispositions;
	private final QmsTerminalQualityPartialDispositionMapper partialDispositions;
	private final QmsTerminalQualityVerdictMapper verdicts;
	private final QmsTerminalQualitySerialMapper serialVerdicts;
	private final QmsTerminalQualityStageMapper inspectionStages;
	private final QmsTerminalQualityTransferMapper transfers;

	/**
	 * 按原工单精确核实末序。观察期间以报工受理为准，跨期后件按当前有效凭证归回原实物。
	 *
	 * @param orderCode 当前工厂的完整工单编码
	 * @param orderId 原单入口传入的校验主键，可为空
	 * @param from 纳入本地报工受理期间的起点
	 * @param to 报工受理期间不包含的终点
	 * @return 同一快照的原报工、待核名单和终局比例
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View inspect(String orderCode, String orderId, LocalDateTime from, LocalDateTime to) {
		validate(orderCode, from, to);
		Long pinnedId = orderId == null ? null : originalId(orderId);
		String factory = access.requireRead();
		Long tenant = TenantContextHolder.getTenantId();
		require(scopes.available(), "原工单和冻结末序目录不可读取，请核对数据库版本及授权");
		Scope scope = scopes.resolve(tenant, factory, orderCode, pinnedId);
		require(scope != null, "无法读取当前工厂的原工单和冻结末序");
		require("READY".equals(scope.state()), scope.reason());
		require(Objects.equals(orderCode, scope.orderCode()) && scope.orderId() != null && scope.orderId() > 0
					&& (pinnedId == null || Objects.equals(pinnedId, scope.orderId()))
					&& scope.operationId() != null && scope.operationId() > 0 && present(scope.operationCode())
					&& present(scope.routeNodeCode()) && present(scope.productCode()) && present(scope.unit()),
				"原工单、末序节点或原单位回执不完整");
		require(scopes.nodeEvidenceAvailable(), "原报工完整范围不可读取，请核对第 547 节及数据库授权");

		Instant observedAt = Instant.now();
		List<OriginGap> missing = scopes.originGaps(tenant, factory, scope.orderId(), scope.operationId(), from, to, MAX_ROWS + 1);
		ensureLimit(missing.size());
		var notices = new ArrayList<String>();
		List<QmsReportedFirstPassDTO.Row> sourceRows;
		// 547 要求所在末序的原件都能确定期间。遇到无时刻原件时，先返还原号供岗位处理。
		boolean originsRead = missing.stream().noneMatch(gap -> Boolean.TRUE.equals(gap.blocksNodeRead()));
		if (!originsRead) {
			sourceRows = List.of();
			notices.add("末序存在缺少全部业务时点的原件，本期其他报工及分类数量暂未读取。请先核实待核原号");
		} else {
			String originalRows = scopes.nodeEvidence(tenant, factory, orderCode, scope.routeNodeCode(), from, to, MAX_ROWS);
			sourceRows = originals.readTerminalOrigins(originalRows, scope.productCode(), scope.unit(), from, to);
		}
		ensureLimit(sourceRows.size() + missing.size());
		Evidence evidence = evidence(tenant, factory, scope, sourceRows, notices);
		var facts = new QmsTerminalQualitySummary(scope.unit(), !missing.isEmpty(), originsRead,
					"NONE".equals(scope.inspectionConfiguration()));
		var rows = new ArrayList<Row>(sourceRows.size() + missing.size());
		for (var source : sourceRows) {
			rows.add(facts.classify(source, evidence, sourceRows));
		}
		for (var gap : missing) {
			require(gap.reportedAt() == null || !gap.reportedAt().isBefore(from) && gap.reportedAt().isBefore(to),
					"原单证据不在当前报工期间");
			rows.add(facts.unlocated(gap));
		}
		return new View("QMS_TERMINAL_FINAL_QUALITY_V1", tenant.toString(), factory, scope.orderId().toString(), orderCode,
					scope.operationId().toString(), scope.operationCode(), scope.routeNodeCode(), scope.productCode(), scope.unit(),
					SECONDS.format(from), SECONDS.format(to), observedAt.toString(), facts.state(), facts.totals(),
					List.copyOf(rows), List.copyOf(notices));
	}

	/** 只把已证属当前范围的原单主键交给证据查询，已排除行只保留历史入库原凭证。 */
	private Evidence evidence(Long tenant, String factory, Scope scope, List<QmsReportedFirstPassDTO.Row> sourceRows,
				List<String> notices) {
		List<Long> reportIds = ids(sourceRows, "REPORT", true);
		List<Long> partialIds = sourceRows.stream().filter(QmsTerminalQualitySummary::partialOriginCandidate)
					.map(row -> originalId(row.reportId())).toList();
		List<Long> ngIds = sourceRows.stream().filter(row -> "NG".equals(row.sourceKind()))
					.filter(row -> QmsTerminalQualitySummary.provenOrigin(row)
							|| QmsTerminalQualitySummary.partialOriginCandidate(row))
					.map(row -> originalId(row.reportId())).toList();
		boolean hasQualityOrigins = !reportIds.isEmpty() || !ngIds.isEmpty();
		boolean dispositionAvailable = !hasQualityOrigins || dispositions.available();
		if (!dispositionAvailable) {
			notices.add("当前数据库无法读取原处置和返工回执，请核对取证目录及查询授权");
		}
		boolean mrbAcceptanceAvailable = dispositionAvailable && hasQualityOrigins && dispositions.exceptionAvailable();
		if (dispositionAvailable && hasQualityOrigins && !mrbAcceptanceAvailable) {
			notices.add("当前数据库无法核对 MRB 放行或让步的完整证据，相关处置保留待核");
		}
		List<Disposition> dispositionRows = dispositionAvailable && hasQualityOrigins
				? dispositions.findDispositions(tenant, factory, scope.orderId(), scope.operationId(), scope.unit(), reportIds,
						ngIds, mrbAcceptanceAvailable)
				: List.of();
		Map<String, List<Portion>> partialRows = readPartialDispositions(tenant, factory, scope, partialIds,
					dispositionAvailable, notices);

		InspectionEvidence inspection = inspectionEvidence(tenant, factory, sourceRows, notices);
		boolean showInspectionHistory = permissions.hasPermission("procedureTask:history");
		StageEvidence stages = readInspectionStages(tenant, factory, scope, sourceRows,
					showInspectionHistory, notices);

		List<Long> historyIds = ids(sourceRows, "REPORT", false);
		boolean canReadInventory = permissions.hasPermission("mes_mesWarehouseLiveStock_view");
		boolean transferAvailable = canReadInventory && (historyIds.isEmpty() || Boolean.TRUE.equals(transfers.mesOriginalInboundAvailable()));
		if (!historyIds.isEmpty() && !transferAvailable) {
			notices.add(canReadInventory ? "当前数据库无法读取 MES 原线边库记账凭证" : "当前岗位未获 MES 线边库存查看权限");
		}
		List<OriginalInbound> inboundRows = transferAvailable && !historyIds.isEmpty()
				? transfers.findMesOriginalInbound(tenant, factory, historyIds) : List.of();
		return new Evidence(dispositionAvailable, transferAvailable, permissions.hasPermission("bad:show"),
					showInspectionHistory, dispositionRows, partialRows, inspection, inboundRows, stages);
	}

	/** 阶段事实支持原单追溯、全检与抽样后的整笔放行，以及原检验处置后的实际净放行。 */
	private StageEvidence readInspectionStages(Long tenant, String factory, Scope scope,
				List<QmsReportedFirstPassDTO.Row> sourceRows, boolean showHistory, List<String> notices) {
		var ids = sourceRows.stream().filter(row -> "REPORT".equals(row.sourceKind()) && QmsTerminalQualitySummary.provenOrigin(row)
					&& ("QUANTITY".equals(row.mode()) || "TRANSFER_CARD".equals(row.mode()) || "PACKAGE_QUANTITY".equals(row.mode())))
					.map(row -> originalId(row.reportId())).toList();
		if (ids.isEmpty()) {
			return new StageEvidence(Map.of(), Map.of(), Map.of());
		}
		if (!inspectionStages.available()) {
			notices.add("当前数据库无法读取原报工的应检阶段及任务事件");
			return new StageEvidence(Map.of(), Map.of(), Map.of());
		}
		boolean partialDisposition = inspectionStages.partialDispositionAvailable();
		if (!partialDisposition) {
			notices.add("当前数据库无法核对原检验部分处置的净放行，请核对第 562 节及数据库授权");
		}
		var facts = inspectionStages.findStages(tenant, factory, scope.orderId(), scope.operationId(), scope.unit(), ids,
					inspectionStages.lateLastVersion(), inspectionStages.wholeEvidenceAvailable(),
						inspectionStages.samplingEvidenceAvailable(), partialDisposition);
		return new StageEvidence(QmsTerminalInspectionStages.summarize(facts, showHistory),
						QmsTerminalInspectionStages.verifiedWholeVerdicts(facts, scope.unit()),
						facts.stream().filter(fact -> fact.releasedParts() != null || fact.dispositionPending() != null
										|| fact.dispositionRejected() != null)
								.collect(Collectors.groupingBy(Fact::reportId)));
	}

	/** 缺部分处置目录时沿用原整份回执和待核状态。 */
	private Map<String, List<Portion>> readPartialDispositions(Long tenant, String factory, Scope scope, List<Long> reportIds,
				boolean dispositionAvailable, List<String> notices) {
		if (reportIds.isEmpty() || !dispositionAvailable) {
			return Map.of();
		}
		if (!partialDispositions.available()) {
			notices.add("当前数据库无法核对同一隔离根的部分处置，相关份额沿原单待核");
			return Map.of();
		}
		return partialDispositions.findPartialDispositions(tenant, factory, scope.orderId(), scope.operationId(),
					scope.unit(), reportIds).stream().collect(Collectors.groupingBy(Portion::reportId));
	}

	/** 数量及逐件链分别读取自己的实物证据，单侧的读取缺口不影响另一种报工对象。 */
	private InspectionEvidence inspectionEvidence(Long tenant, String factory, List<QmsReportedFirstPassDTO.Row> rows,
				List<String> notices) {
		List<Long> quantityIds = new ArrayList<>();
		List<Long> serialIds = new ArrayList<>();
		for (var row : rows) {
			if ("REPORT".equals(row.sourceKind()) && QmsTerminalQualitySummary.provenOrigin(row)) {
				var candidates = QmsTerminalQualitySummary.serialMode(row.mode()) ? serialIds : quantityIds;
				candidates.add(originalId(row.reportId()));
			}
		}
		boolean quantityAvailable = quantityIds.isEmpty() || Boolean.TRUE.equals(verdicts.available());
		boolean serialAvailable = serialIds.isEmpty() || Boolean.TRUE.equals(serialVerdicts.available());
		var facts = new ArrayList<Verdict>(quantityIds.size() + serialIds.size());
		if (!quantityAvailable) {
			notices.add("当前数据库无法读取数量型原报工的正式检验应用原件");
		} else if (!quantityIds.isEmpty()) {
			facts.addAll(verdicts.findOriginalVerdicts(tenant, factory, quantityIds));
		}
		if (!serialAvailable) {
			notices.add("当前数据库无法读取逐件原报工的正式检验应用原件");
		} else if (!serialIds.isEmpty()) {
			facts.addAll(serialVerdicts.findOriginalSerialVerdicts(tenant, factory, serialIds));
		}
		return new InspectionEvidence(quantityAvailable, serialAvailable, List.copyOf(facts));
	}

	private static List<Long> ids(List<QmsReportedFirstPassDTO.Row> rows, String kind, boolean effectiveOnly) {
		return rows.stream().filter(row -> kind.equals(row.sourceKind())
					&& (!effectiveOnly || QmsTerminalQualitySummary.provenOrigin(row)))
				.map(row -> originalId(row.reportId())).toList();
	}

	private static void validate(String orderCode, LocalDateTime from, LocalDateTime to) {
		require(present(orderCode) && orderCode.chars().noneMatch(Character::isISOControl), "请填写完整原工单编码");
		require(from != null && to != null && from.getYear() >= 1 && to.getYear() <= 9999
					&& from.getNano() == 0 && to.getNano() == 0 && from.isBefore(to)
					&& Duration.between(from, to).compareTo(Duration.ofDays(31)) <= 0,
				"报工时段须为有效的本地整秒区间，最长 31 天");
	}

	private static boolean present(String code) {
		return code != null && !code.isBlank() && code.length() <= 100 && code.equals(code.strip());
	}

	private static Long originalId(String value) {
		require(value != null && ID.matcher(value).matches(), "原单主键格式不合法");
		try {
			return Long.valueOf(value);
		} catch (NumberFormatException exception) {
			throw new CheckedException("原单主键超出有效范围", exception);
		}
	}

	private static void ensureLimit(int size) {
		require(size <= MAX_ROWS, "原报工和待核原件超过 500 笔，请缩短报工期间");
	}

	/** 同一快照的独立证据批次及凭证展示权限。 */
	record Evidence(boolean dispositionAvailable, boolean transferAvailable, boolean showDispositionReferences,
				boolean showInspectionHistory, List<Disposition> dispositions, Map<String, List<Portion>> partialDispositions,
				InspectionEvidence inspection, List<OriginalInbound> inbounds, StageEvidence stages) {
	}

	/** 追溯视图按岗位隐藏原事件，终局计算保留实际放行的整量判定和待核分段凭证。 */
	record StageEvidence(Map<String, List<InspectionStage>> trace, Map<String, Verdict> wholeVerdicts,
				Map<String, List<Fact>> partialReleases) {
	}

	/** 数量与逐件证据目录的可读状态，以及本次按原报工读取的正式检验应用。 */
	record InspectionEvidence(boolean quantityAvailable, boolean serialAvailable, List<Verdict> verdicts) {

		boolean availableFor(String mode) {
			return QmsTerminalQualitySummary.serialMode(mode) ? serialAvailable : quantityAvailable;
		}
	}
}
