package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.DayView;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.OrderNodeView;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.ProductView;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.UnitView;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.UnresolvedRow;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Attribution;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Dimension;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.DimensionGroup;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Row;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Totals;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.View;
import com.kitex.mom.qms.mapper.QmsReportedFirstPassMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 核对已授权的原报工总体和首判，工单与物料查询共用原单验证和数量口径。 */
@Service
@RequiredArgsConstructor
public class QmsReportedFirstPassService {

	private static final int MAX_ROWS = 500;
	private static final int MAX_NODE_SCOPES = 40;
	static final int REPORT_MAX_ROWS = 10_000;
	private static final int REPORT_MAX_NODE_SCOPES = 300;
	private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
				.withResolverStyle(ResolverStyle.STRICT);
	private static final Pattern NODE_CODE = Pattern.compile("RN-[1-9][0-9]{0,18}");
	private static final Pattern NUMERIC_ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final Set<String> STATES = Set.of("INSPECTION", "EXEMPT", "DIRECT_NG", "DIRECT_NG_UNMATCHED",
				"PENDING", "UNKNOWN", "EXCLUDED");
	private static final Set<String> MODES = Set.of("QUANTITY", "ONE_CODE", "PACKAGE_ONE_CODE", "TRANSFER_CARD", "PACKAGE_QUANTITY");
	private static final String INVALID = "原报工总体的证据结构或数量不一致，请核对原单";

	private final QmsInspectionHistorySupport access;
	private final QmsReportedFirstPassMapper mapper;

	/**
	 * 读取同一快照中的全量原单及首判。超过 500 笔、证据不完整或所选组织无权限时拒绝返回片段统计。
	 *
	 * @param orderCode 当前实际工厂精确工单编码
	 * @param routeNodeCode 原工程冻结的稳定节点编码
	 * @param reportedFrom 原报工本地整秒起点，包含该时刻
	 * @param reportedTo 原报工本地整秒终点，不包含该时刻
	 * @return 原报工明细及有依据的总体、覆盖率和首过率
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View inspect(String orderCode, String routeNodeCode, LocalDateTime reportedFrom, LocalDateTime reportedTo) {
		String factory = access.requireRead();
		Long tenant = TenantContextHolder.getTenantId();
		require(orderCode != null && !orderCode.isBlank() && orderCode.length() <= 100
					&& orderCode.equals(orderCode.strip()), "请填写完整原工单编码");
		require(routeNodeCode != null && NODE_CODE.matcher(routeNodeCode).matches(), "请选择原工单的冻结稳定节点");
		requireWindow(reportedFrom, reportedTo);
		require(mapper.available(), "原报工首判总体尚不可用，请核对数据库版本及授权");
		Boolean pieceScopeAvailable = mapper.pieceScopeAvailable();
		require(!Boolean.FALSE.equals(pieceScopeAvailable), "原报工逐件统计缺少执行权限，请核对数据库授权");
		Boolean dimensionScopeAvailable = mapper.dimensionScopeAvailable();
		require(!Boolean.FALSE.equals(dimensionScopeAvailable), "班次和产线统计缺少执行权限，请核对数据库授权");
		boolean attributed = Boolean.TRUE.equals(dimensionScopeAvailable);
		String raw;
		// 按当前累计库已安装的版本读取一个总体，权限错误不回退到旧口径。
		if (attributed) {
			raw = mapper.dimensionScope(tenant, factory, orderCode, routeNodeCode, reportedFrom, reportedTo);
		} else if (Boolean.TRUE.equals(pieceScopeAvailable)) {
			raw = mapper.pieceScope(tenant, factory, orderCode, routeNodeCode, reportedFrom, reportedTo);
		} else {
			raw = mapper.scope(tenant, factory, orderCode, routeNodeCode, reportedFrom, reportedTo);
		}
		require(raw != null, "当前工厂未找到可唯一核实的原工单、冻结节点或完整报工范围");
		JsonNode root = QmsInspectionBasisJson.read(raw, JsonNode.class);
		require(root != null && root.isObject() && root.path("rows").isArray(), INVALID);
		var candidates = root.get("rows");
		require(candidates.size() <= MAX_ROWS, "原报工超过 500 笔，请缩小时间范围后重试");
		String product = requiredText(root, "productCode", 100);
		String unit = requiredText(root, "unit", 100);
		var rows = readRows(candidates, unit, reportedFrom, reportedTo, attributed, new HashSet<>(), MAX_ROWS);
		var summary = summarize(unit, rows);
		return new View(tenant.toString(), factory, orderCode, routeNodeCode, product, unit, SECONDS.format(reportedFrom),
					SECONDS.format(reportedTo), Instant.now().toString(), summary.state(), summary.totals(),
					rows, attributed ? groups(unit, rows) : null);
	}

	/**
	 * 从同一授权工厂的原报工查出物料、主工序和期间总体，按冻结单位、受理日以及派工归属汇总。
	 *
	 * @param productCode 原工单物料精确编码
	 * @param processCode 工艺冻结主工序精确编码
	 * @param reportedFrom 原报工本地半开窗口起点
	 * @param reportedTo 原报工本地半开窗口终点
	 * @return 物料工序的各冻结单位、期间趋势、节点原件及无法归属的原单
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductView inspectProduct(String productCode, String processCode, LocalDateTime reportedFrom, LocalDateTime reportedTo) {
		String factory = access.requireRead();
		Long tenant = TenantContextHolder.getTenantId();
		validateProductScope(productCode, processCode, reportedFrom, reportedTo);
		require(mapper.productScopeAvailable(), "跨工单首判统计尚不可用，请核对数据库版本及授权");
		String raw = mapper.productScope(tenant, factory, productCode, processCode, reportedFrom, reportedTo);
		return productView(raw, tenant, factory, productCode, processCode, reportedFrom, reportedTo, MAX_ROWS, MAX_NODE_SCOPES);
	}

	/** 仅由已认领的报表任务在固定数据库快照中调用，组织来自该任务的实名提交事实。 */
	ProductView inspectReport(Long tenant, String factory, String productCode, String processCode,
				LocalDateTime from, LocalDateTime to) {
		validateProductScope(productCode, processCode, from, to);
		String raw = mapper.reportProductScope(tenant, factory, productCode, processCode, from, to);
		return productView(raw, tenant, factory, productCode, processCode, from, to, REPORT_MAX_ROWS, REPORT_MAX_NODE_SCOPES);
	}

	void validateProductScope(String productCode, String processCode, LocalDateTime from, LocalDateTime to) {
		require(preciseCode(productCode), "请选择或填写完整物料编码");
		require(preciseCode(processCode), "请选择或填写完整工序编码");
		requireWindow(from, to);
	}

	/** 实时查询与后台报表都用同一套身份、数量守恒、同件风险和分组合同。 */
	private ProductView productView(String raw, Long tenant, String factory, String productCode, String processCode,
				LocalDateTime reportedFrom, LocalDateTime reportedTo, int rowLimit, int nodeLimit) {
		require(raw != null, "当前工厂无法核实所选物料工序的完整原报工范围");
		JsonNode root = QmsInspectionBasisJson.read(raw, JsonNode.class);
		require(root != null && root.isObject() && productCode.equals(requiredText(root, "productCode", 100))
					&& processCode.equals(requiredText(root, "processCode", 100)) && root.path("limitExceeded").isBoolean(), INVALID);
		if (root.path("limitExceeded").booleanValue()) {
			String reason = "NODE_SCOPES".equals(root.path("limitReason").asText())
						? "工单工序节点超过 " + nodeLimit + " 个" : "原报工及待核原件超过 " + rowLimit + " 笔";
			throw new CheckedException(reason + "，请缩小时间范围后重试");
		}
		var scopes = root.path("scopes");
		var unresolvedSources = root.path("unresolvedRows");
		require(scopes.isArray() && scopes.size() <= nodeLimit && unresolvedSources.isArray()
					&& unresolvedSources.size() <= rowLimit
					&& root.path("unresolvedCount").isInt() && root.path("unresolvedCount").intValue() == unresolvedSources.size(), INVALID);
		var seen = new HashSet<SourceKey>();
		var unresolved = readUnresolved(unresolvedSources, reportedFrom, reportedTo, seen);
		var units = new TreeMap<String, List<OrderNodeView>>();
		var nodes = new HashSet<List<String>>();
		for (var scope : scopes) {
			String order = requiredText(scope, "orderCode", 100);
			String node = requiredText(scope, "routeNodeCode", 40);
			String unit = requiredText(scope, "unit", 100);
			require(preciseCode(order) && NODE_CODE.matcher(node).matches() && nodes.add(List.of(order, node))
						&& scope.path("rows").isArray() && !scope.path("rows").isEmpty(), INVALID);
			var rows = readRows(scope.get("rows"), unit, reportedFrom, reportedTo, true, seen, rowLimit);
			var summary = summarize(unit, rows);
			units.computeIfAbsent(unit, ignored -> new ArrayList<>())
						.add(new OrderNodeView(order, node, summary.state(), summary.totals(), rows));
		}
		var risk = ambiguousOriginals(root.path("ambiguousOriginals"), units);
		var result = units.entrySet().stream().map(unit -> unitView(unit.getKey(), unit.getValue(), unresolved, risk)).toList();
		return new ProductView(tenant.toString(), factory, productCode, processCode, SECONDS.format(reportedFrom),
					SECONDS.format(reportedTo), Instant.now().toString(), unresolved.size(), result, unresolved);
	}

	private static boolean preciseCode(String code) {
		return code != null && !code.isBlank() && code.length() <= 100 && code.equals(code.strip());
	}

	/** 从授权的第 547 节节点读取复用原件身份及份额校验。首判结论仍供原统计使用。 */
	List<Row> readTerminalOrigins(String raw, String product, String unit, LocalDateTime from, LocalDateTime to) {
		require(raw != null, "无法核对原工单、末序或完整报工总体");
		JsonNode root = QmsInspectionBasisJson.read(raw, JsonNode.class);
		require(root != null && root.isObject() && root.path("rows").isArray()
					&& product.equals(requiredText(root, "productCode", 100))
					&& unit.equals(requiredText(root, "unit", 100)), INVALID);
		return readRows(root.get("rows"), unit, from, to, true, new HashSet<>(), MAX_ROWS);
	}

	private void requireWindow(LocalDateTime from, LocalDateTime to) {
		require(from != null && to != null && from.getNano() == 0 && to.getNano() == 0
					&& from.isBefore(to) && Duration.between(from, to).compareTo(Duration.ofDays(31)) <= 0,
					"报工时段须为有效的本地整秒区间，最长 31 天");
	}

	/** 已归属与无从归属的原件共同遵守总量上限和来源身份唯一性。 */
	private List<Row> readRows(JsonNode candidates, String unit, LocalDateTime from, LocalDateTime to, boolean attributed,
				Set<SourceKey> seen, int rowLimit) {
		require(candidates.size() <= rowLimit - seen.size(), "原报工超过 " + rowLimit + " 笔，请缩小时间范围后重试");
		var rows = new ArrayList<Row>(candidates.size());
		for (JsonNode candidate : candidates) {
			var row = row(candidate, unit, from, to, attributed);
			require(seen.add(sourceKey(row)), "原报工总体存在重复原单，无法核定数量");
			rows.add(row);
		}
		return List.copyOf(rows);
	}

	private List<UnresolvedRow> readUnresolved(JsonNode sources, LocalDateTime from, LocalDateTime to, Set<SourceKey> seen) {
		var unresolved = new ArrayList<UnresolvedRow>(sources.size());
		for (var source : sources) {
			var key = sourceKey(source);
			String at = optionalText(source, "reportedAt", 19);
			require(seen.add(key) && (at == null || inWindow(at, from, to)), INVALID);
			unresolved.add(new UnresolvedRow(key.kind(), key.id(), optionalText(source, "orderCode", 100),
						optionalText(source, "operationCode", 100), at, requiredText(source, "reason", 1000)));
		}
		return List.copyOf(unresolved);
	}

	/** 工件识别仅使用规范单件码。重复工序的同单不同冻结节点仍保留独立执行次数。 */
	private Set<SourceKey> ambiguousOriginals(JsonNode source, Map<String, List<OrderNodeView>> units) {
		var included = new HashSet<SourceKey>();
		var pieces = new LinkedHashMap<String, Map<String, List<SourceKey>>>();
		for (var orders : units.values()) {
			for (var order : orders) {
				for (var row : order.rows()) {
					if (!included(row)) {
						continue;
					}
					var key = sourceKey(row);
					included.add(key);
					if (row.identifier() != null && ("ONE_CODE".equals(row.mode()) || "PACKAGE_ONE_CODE".equals(row.mode()))) {
						pieces.computeIfAbsent(row.identifier(), ignored -> new LinkedHashMap<>())
									.computeIfAbsent(order.orderCode(), ignored -> new ArrayList<>()).add(key);
					}
				}
			}
		}
		require(source.isArray() && source.size() <= included.size(), INVALID);
		var risk = new HashSet<SourceKey>();
		for (var candidate : source) {
			var key = sourceKey(candidate);
			require(included.contains(key) && risk.add(key), INVALID);
		}
		for (var orders : pieces.values()) {
			if (orders.size() > 1) {
				orders.values().forEach(risk::addAll);
			}
		}
		return risk;
	}

	/** 按原单位累计原量，日趋势与班产线汇总都沿同一份已经取证的原单。 */
	private UnitView unitView(String unit, List<OrderNodeView> orders, List<UnresolvedRow> unresolved, Set<SourceKey> risk) {
		var rows = orders.stream().flatMap(order -> order.rows().stream()).toList();
		var aggregateRows = rows.stream().map(row -> risk.contains(sourceKey(row)) ? pendingPhysicalRow(row) : row).toList();
		int unsafeOriginals = (int) rows.stream().filter(row -> risk.contains(sourceKey(row))).count();
		var summary = summarize(unit, aggregateRows);
		var total = withoutBlockedRates(summary, unresolved.size(), unsafeOriginals);
		var byDay = new TreeMap<String, List<Row>>();
		for (var row : aggregateRows) {
			byDay.computeIfAbsent(row.reportedAt().substring(0, 10), ignored -> new ArrayList<>()).add(row);
		}
		var trend = new ArrayList<DayView>(byDay.size());
		for (var day : byDay.entrySet()) {
			String date = day.getKey();
			int unresolvedToday = (int) unresolved.stream()
						.filter(row -> row.reportedAt() == null || row.reportedAt().startsWith(date)).count();
			int uncertain = (int) rows.stream().filter(row -> row.reportedAt().startsWith(date)
						? risk.contains(sourceKey(row)) : unsureDirectDefect(row)).count();
			var dayTotal = withoutBlockedRates(summarize(unit, day.getValue()), unresolvedToday, uncertain);
			trend.add(new DayView(date, dayTotal.state(), dayTotal.totals(), day.getValue().size(), unresolvedToday + uncertain));
		}
		var grouped = groups(unit, rows, unresolved.size(), risk);
		return new UnitView(unit, total.state(), total.totals(), unresolved.size() + unsafeOriginals, List.copyOf(trend),
					List.copyOf(orders), grouped);
	}

	/** 可证明属于单一节点的首判留在原单，跨工单疑似同件从物料级的已核量排除。 */
	private Row pendingPhysicalRow(Row row) {
		return new Row(row.sourceKind(), row.reportId(), row.requestId(), row.arrangeCode(), row.reportedAt(), row.mode(), row.unit(),
					row.quantity(), "UNKNOWN", row.inspectionTaskId(), null, null, "跨工单规范件码的实物归属需核对",
					row.identifier(), row.packageIdentifier(), null, null, row.attribution());
	}

	/** 上层范围仍有待核原件时保留已验证分项，隐藏可能不完整的总体及比例。 */
	private Summary withoutBlockedRates(Summary summary, int unassigned, int overlap) {
		if (unassigned == 0 && overlap == 0 || unassigned == 0 && "EMPTY".equals(summary.state())) {
			return summary;
		}
		var totals = summary.totals();
		return new Summary("PARTIAL", new Totals(null, totals.verifiedQuantity(), totals.firstPassed(), totals.inspectionFailed(),
					totals.directDefect(), null, null, null, totals.unresolvedCount(), unassigned == 0 ? totals.declaredQuantity() : null,
					totals.exemptQuantity(), unassigned == 0 ? totals.reportedYield() : null));
	}

	/** 真正出数的原单要核对来源类型、原单位及首判数量守恒；待核行不能夹带首判数量。 */
	private Row row(JsonNode source, String scopeUnit, LocalDateTime from, LocalDateTime to, boolean attributed) {
		require(source.isObject(), INVALID);
		String kind = requiredText(source, "sourceKind", 10);
		String state = requiredText(source, "state", 32);
		String reportId = identifier(source, "reportId", true);
		String requestId = optionalText(source, "requestId", 200);
		String arrangeCode = optionalText(source, "arrangeCode", 100);
		String reportedAt = requiredText(source, "reportedAt", 19);
		String mode = optionalText(source, "mode", 40);
		String unit = optionalText(source, "unit", 100);
		String inspection = identifier(source, "inspectionTaskId", false);
		BigDecimal quantity = quantity(source, "quantity");
		BigDecimal passed = quantity(source, "firstPassed");
		BigDecimal failed = quantity(source, "firstFailed");
		String reason = optionalText(source, "reason", 1000);
		String carrier = optionalText(source, "identifier", 100);
		String packageIdentifier = optionalText(source, "packageIdentifier", 100);
		String inspectionEvent = identifier(source, "inspectionEventId", false);
		String inspectionPiece = identifier(source, "inspectionPieceId", false);
		require(("REPORT".equals(kind) || "NG".equals(kind)) && STATES.contains(state), INVALID);
		boolean pieceMode = "ONE_CODE".equals(mode) || "PACKAGE_ONE_CODE".equals(mode);
		require(carrier == null || pieceMode || "REPORT".equals(kind) && ("TRANSFER_CARD".equals(mode) || "PACKAGE_QUANTITY".equals(mode)),
					INVALID);
		require(packageIdentifier == null || carrier != null && "PACKAGE_ONE_CODE".equals(mode), INVALID);
		boolean verifiedPiece = pieceMode && "INSPECTION".equals(state);
		require(verifiedPiece == (inspectionEvent != null) && verifiedPiece == (inspectionPiece != null), INVALID);
		// 包装逐件在正式初封前已经形成实物待装记录，当时没有原外箱码。
		require(!verifiedPiece || carrier != null && quantity != null && quantity.compareTo(BigDecimal.ONE) == 0, INVALID);
		require(inWindow(reportedAt, from, to), "原报工时刻不在所选报工区间内");
		boolean verified = "INSPECTION".equals(state) || "EXEMPT".equals(state) || "DIRECT_NG".equals(state);
		if (verified || "PENDING".equals(state) || "DIRECT_NG_UNMATCHED".equals(state)) {
			require(arrangeCode != null && requestId != null && mode != null && MODES.contains(mode)
						&& scopeUnit.equals(unit) && quantity != null && quantity.signum() > 0, INVALID);
		}
		if (verified) {
			require(passed != null && failed != null && passed.add(failed).compareTo(quantity) == 0, INVALID);
			require(switch (state) {
				case "INSPECTION" -> "REPORT".equals(kind) && inspection != null;
				case "EXEMPT" -> "REPORT".equals(kind) && failed.signum() == 0;
				case "DIRECT_NG" -> "NG".equals(kind) && passed.signum() == 0;
				default -> false;
			}, INVALID);
		} else {
			require(passed == null && failed == null, INVALID);
			require(!"DIRECT_NG_UNMATCHED".equals(state) || "NG".equals(kind), INVALID);
		}
		return new Row(kind, reportId, requestId, arrangeCode, reportedAt, mode, unit, decimal(quantity), state, inspection,
					decimal(passed), decimal(failed), reason, carrier, packageIdentifier, inspectionEvent, inspectionPiece,
					attributed ? attribution(source.path("attribution")) : null);
	}

	/** 归属必须带原证据。缺码时只返回待核原因与已独立证明的另一维。 */
	private Attribution attribution(JsonNode source) {
		require(source.isObject(), INVALID);
		String shift = optionalText(source, "shiftCode", 100);
		String line = optionalText(source, "lineCode", 100);
		String shiftName = optionalText(source, "shiftName", 200);
		String lineName = optionalText(source, "lineName", 200);
		String worksite = optionalText(source, "worksiteCode", 100);
		String shiftSource = optionalText(source, "shiftSource", 64);
		String lineSource = optionalText(source, "lineSource", 64);
		String shiftReason = optionalText(source, "shiftReason", 1000);
		String lineReason = optionalText(source, "lineReason", 1000);
		String shiftReference = identifier(source, "shiftReferenceId", false);
		String lineReference = identifier(source, "lineReferenceId", false);
		String lineId = identifier(source, "lineId", false);
		require(shift == null ? shiftName == null && shiftSource == null && shiftReference == null
					: shiftSource != null && shiftReference != null && shift.equals(shift.strip()), INVALID);
		require(line == null ? lineName == null && lineSource == null && lineReference == null && lineId == null
					: lineSource != null && lineReference != null && lineId != null && line.equals(line.strip()) && worksite != null, INVALID);
		return new Attribution(shift, shiftName, line, lineName, worksite, shiftSource, lineSource, shiftReason, lineReason,
					shiftReference, lineReference, lineId);
	}

	/** 三种互斥分区只使用同一次全范围已定性的原报工行。 */
	private List<DimensionGroup> groups(String unit, List<Row> rows) {
		return groups(unit, rows, 0, Set.of());
	}

	private List<DimensionGroup> groups(String unit, List<Row> rows, int unassigned, Set<SourceKey> collision) {
		var result = new ArrayList<DimensionGroup>();
		int directOverlap = (int) rows.stream().filter(this::unsureDirectDefect).count();
		for (var dimension : Dimension.values()) {
			var partitions = new LinkedHashMap<DimensionKey, List<Row>>();
			for (var row : rows) {
				var key = dimensionKey(dimension, row.attribution());
				partitions.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
			}
			// 待归属范围先按已知轴计数，避免每个班线小组再次遍历全份报工。
			var missingCounts = new HashMap<DimensionKey, Integer>();
			var unassignedShiftByLine = new HashMap<String, Integer>();
			for (var entry : partitions.entrySet()) {
				var key = entry.getKey();
				if (!missing(key, dimension)) {
					continue;
				}
				int count = (int) entry.getValue().stream().filter(this::included).count();
				missingCounts.put(key, count);
				if (key.shift() == null && key.lineId() != null) {
					unassignedShiftByLine.merge(key.lineId(), count, Integer::sum);
				}
			}
			for (var entry : partitions.entrySet()) {
				var key = entry.getKey();
				var members = entry.getValue();
				int pending = unassigned + pendingAttribution(dimension, key, missingCounts, unassignedShiftByLine);
				// 同码疑点沿受影响的原单归组，实物互斥未证的直报不良仍可能与组外原件重叠。
				int overlap = directOverlap;
				var groupRows = new ArrayList<Row>(members.size());
				for (var row : members) {
					if (unsureDirectDefect(row)) {
						overlap--;
					}
					if (collision.contains(sourceKey(row))) {
						overlap++;
						groupRows.add(pendingPhysicalRow(row));
					} else {
						groupRows.add(row);
					}
				}
				result.add(dimensionGroup(unit, dimension, key, groupRows, pending, overlap, unassigned != 0));
			}
		}
		return List.copyOf(result);
	}

	private int pendingAttribution(Dimension dimension, DimensionKey key, Map<DimensionKey, Integer> missingCounts,
				Map<String, Integer> unassignedShiftByLine) {
		if (missing(key, dimension)) {
			return missingCounts.getOrDefault(key, 0);
		}
		int allUnknown = missingCounts.getOrDefault(new DimensionKey(null, null, null), 0);
		if (dimension != Dimension.SHIFT_LINE) {
			return allUnknown;
		}
		return allUnknown + missingCounts.getOrDefault(new DimensionKey(key.shift(), null, null), 0)
					+ unassignedShiftByLine.getOrDefault(key.lineId(), 0);
	}

	/** 组外缺归属的原行可能进入本组，组外没有互斥证明的直报只阻塞严格实物口径。 */
	private DimensionGroup dimensionGroup(String unit, Dimension dimension, DimensionKey key, List<Row> members,
				int pending, int globalOverlap, boolean entireScopePending) {
		var summary = summarize(unit, members);
		int overlap = "EMPTY".equals(summary.state()) && pending == 0 ? 0 : globalOverlap;
		var totals = summary.totals();
		if (pending != 0 || overlap != 0) {
			totals = new Totals(overlap != 0 || entireScopePending ? null : totals.totalQuantity(), totals.verifiedQuantity(), totals.firstPassed(),
						totals.inspectionFailed(), totals.directDefect(),
						overlap != 0 || entireScopePending ? null : totals.unresolvedQuantity(),
						null, null, totals.unresolvedCount(), entireScopePending ? null : totals.declaredQuantity(), totals.exemptQuantity(),
						pending != 0 ? null : totals.reportedYield());
		}
		return new DimensionGroup(dimension, key.shift(), dimensionName(key.shift(), members, Attribution::shiftName),
					key.line(), dimensionName(key.line(), members, Attribution::lineName), key.lineId(),
					pending != 0 || overlap != 0 ? "PARTIAL" : summary.state(), totals, members.size(), pending, overlap);
	}

	private DimensionKey dimensionKey(Dimension dimension, Attribution attribution) {
		return new DimensionKey(dimension == Dimension.LINE ? null : attribution.shiftCode(),
					dimension == Dimension.SHIFT ? null : attribution.lineCode(),
					dimension == Dimension.SHIFT ? null : attribution.lineId());
	}

	private boolean missing(DimensionKey key, Dimension dimension) {
		return (dimension != Dimension.LINE && key.shift() == null) || (dimension != Dimension.SHIFT && key.line() == null);
	}

	private boolean included(Row row) {
		return !"EXCLUDED".equals(row.state());
	}

	private boolean unsureDirectDefect(Row row) {
		return "NG".equals(row.sourceKind()) && ("DIRECT_NG_UNMATCHED".equals(row.state()) || "UNKNOWN".equals(row.state()));
	}

	private SourceKey sourceKey(Row row) {
		return new SourceKey(row.sourceKind(), row.reportId());
	}

	private SourceKey sourceKey(JsonNode source) {
		String kind = requiredText(source, "sourceKind", 10);
		require("REPORT".equals(kind) || "NG".equals(kind), INVALID);
		return new SourceKey(kind, identifier(source, "reportId", true));
	}

	/** 同编码遇到不同历史名称时只展示编码，避免拿最后一笔名称替换原单。 */
	private String dimensionName(String code, List<Row> rows, Function<Attribution, String> field) {
		if (code == null) {
			return null;
		}
		var names = rows.stream().map(Row::attribution).map(field).filter(Objects::nonNull).distinct().limit(2).toList();
		return names.size() == 1 ? names.get(0) : null;
	}

	/** 未配对的生产不良只参加同单位报工量核对，免检单保留在总体但不能填入首次检验覆盖量。 */
	private Summary summarize(String unit, List<Row> rows) {
		BigDecimal declared = BigDecimal.ZERO;
		BigDecimal passed = BigDecimal.ZERO;
		BigDecimal failed = BigDecimal.ZERO;
		BigDecimal direct = BigDecimal.ZERO;
		BigDecimal matchedDirect = BigDecimal.ZERO;
		BigDecimal exempt = BigDecimal.ZERO;
		boolean declaredKnown = true;
		boolean strictTotalKnown = true;
		boolean declaredVerdictsComplete = true;
		int unresolved = 0;
		int included = 0;
		for (var row : rows) {
			String state = row.state();
			if (!included(row)) {
				continue;
			}
			included++;
			boolean unmatched = "DIRECT_NG_UNMATCHED".equals(state);
			boolean pendingReport = "PENDING".equals(state) && "REPORT".equals(row.sourceKind());
			boolean verified = row.firstPassed() != null;
			boolean knownQuantity = row.quantity() != null && unit.equals(row.unit()) && (verified || unmatched || pendingReport);
			BigDecimal quantity = knownQuantity ? new BigDecimal(row.quantity()) : null;
			if (quantity == null) {
				declaredKnown = false;
				strictTotalKnown = false;
			} else {
				declared = declared.add(quantity);
			}
			if ("INSPECTION".equals(state)) {
				passed = passed.add(new BigDecimal(row.firstPassed()));
				failed = failed.add(new BigDecimal(row.firstFailed()));
			} else if ("DIRECT_NG".equals(state)) {
				matchedDirect = matchedDirect.add(quantity);
				direct = direct.add(quantity);
			} else if ("EXEMPT".equals(state)) {
				exempt = exempt.add(quantity);
				unresolved++;
			} else {
				unresolved++;
				if (unmatched) {
					strictTotalKnown = false;
					if (quantity != null) {
						direct = direct.add(quantity);
					}
				} else {
					declaredVerdictsComplete = false;
				}
			}
		}
		BigDecimal verified = passed.add(failed).add(matchedDirect);
		BigDecimal total = strictTotalKnown ? declared : null;
		boolean complete = total != null && unresolved == 0;
		String state = included == 0 ? "EMPTY" : complete ? "READY" : "PARTIAL";
		return new Summary(state, new Totals(decimal(total), decimal(verified), decimal(passed), decimal(failed), decimal(direct),
					total == null ? null : decimal(total.subtract(verified)), ratio(verified, total), complete ? ratio(passed, total) : null,
					unresolved, declaredKnown ? decimal(declared) : null, decimal(exempt),
					declaredKnown && declaredVerdictsComplete ? ratio(passed.add(exempt), declared) : null));
	}

	private boolean inWindow(String value, LocalDateTime from, LocalDateTime to) {
		try {
			LocalDateTime at = LocalDateTime.parse(value, SECONDS);
			return !at.isBefore(from) && at.isBefore(to);
		} catch (DateTimeParseException failure) {
			throw new CheckedException("原报工时刻的格式不完整", failure);
		}
	}

	private String identifier(JsonNode source, String name, boolean required) {
		String value = required ? requiredText(source, name, 19) : optionalText(source, name, 19);
		require(value == null || NUMERIC_ID.matcher(value).matches()
					&& (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0), INVALID);
		return value;
	}

	private BigDecimal quantity(JsonNode source, String name) {
		String value = optionalText(source, name, 100);
		require(value == null || DECIMAL.matcher(value).matches(), INVALID);
		return value == null ? null : new BigDecimal(value);
	}

	private String requiredText(JsonNode source, String name, int max) {
		String value = optionalText(source, name, max);
		require(value != null, INVALID);
		return value;
	}

	private String optionalText(JsonNode source, String name, int max) {
		var value = source.get(name);
		if (value == null || value.isNull()) {
			return null;
		}
		require(value.isTextual() && !value.textValue().isBlank() && value.textValue().length() <= max, INVALID);
		return value.textValue();
	}

	private String ratio(BigDecimal numerator, BigDecimal denominator) {
		return denominator == null || denominator.signum() == 0 ? null : decimal(numerator.divide(denominator, 10, RoundingMode.HALF_UP));
	}

	private String decimal(BigDecimal quantity) {
		return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
	}

	private record Summary(String state, Totals totals) {
	}

	private record DimensionKey(String shift, String line, String lineId) {
	}

	private record SourceKey(String kind, String id) {
	}
}
