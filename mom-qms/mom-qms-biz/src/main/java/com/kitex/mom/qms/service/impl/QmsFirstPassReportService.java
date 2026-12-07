package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.OriginalRow;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.PageView;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.RunRequest;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.RunView;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.UnitSummary;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.OrderNodeView;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.UnresolvedRow;
import com.kitex.mom.qms.mapper.QmsFirstPassReportMapper;
import com.kitex.mom.qms.mapper.QmsFirstPassReportMapper.ClaimedJob;
import com.kitex.mom.qms.mapper.QmsFirstPassReportMapper.Owner;
import com.kitex.mom.qms.mapper.QmsFirstPassReportMapper.Query;
import com.kitex.mom.qms.mapper.QmsFirstPassReportMapper.RowFilter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** 大用量报工按实名请求排队。汇总与分页原件在同一快照完成，且只允许当前授权的提交人查看。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class QmsFirstPassReportService {

	private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
				.withResolverStyle(ResolverStyle.STRICT);
	private static final Set<String> DIMENSIONS = Set.of("SHIFT", "LINE", "SHIFT_LINE");
	private static final Pattern NODE = Pattern.compile("RN-[1-9][0-9]{0,18}");
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final int MAX_PAGE_SIZE = 100;
	private static final int MAX_PAGE_OFFSET = QmsReportedFirstPassService.REPORT_MAX_ROWS;
	private static final String UNAVAILABLE = "大批量报表尚不可用，请核对数据库版本及授权";
	private static final String MISSING = "未找到本人在当前工厂的报表，或快照已过期";

	private final QmsInspectionHistorySupport access;
	private final QmsReportedFirstPassService statistics;
	private final QmsFirstPassReportMapper mapper;
	private final PlatformTransactionManager transactionManager;

	/** 按客户端原 UUID 提交。同号同范围回读，不能把未知回执换成另一份报表。 */
	public RunView enqueue(RunRequest request) {
		var owner = authorizedOwner();
		require(mapper.available(), UNAVAILABLE);
		require(request != null, "请填写报表查询范围");
		String id = requestId(request.requestId());
		var from = timestamp(request.reportedFrom());
		var to = timestamp(request.reportedTo());
		statistics.validateProductScope(request.productCode(), request.processCode(), from, to);
		mapper.enqueue(owner, new Query(id, request.productCode(), request.processCode(), from, to));
		var run = decode(mapper.readRun(owner, id), RunView.class, "当前工厂已有您的报表在计算，或队列暂满，请从最近报表查看");
		require(request.productCode().equals(run.productCode()) && request.processCode().equals(run.processCode())
					&& request.reportedFrom().equals(run.reportedFrom()) && request.reportedTo().equals(run.reportedTo()),
					"同一报表编号已用于其他范围，请用原范围回读");
		return run;
	}

	/** 查看本人在当前授权工厂的最近五笔未过期提交。 */
	public List<RunView> recent() {
		var owner = authorizedOwner();
		require(mapper.available(), UNAVAILABLE);
		return mapper.recent(owner).stream().map(run -> decode(run, RunView.class, MISSING)).toList();
	}

	/** 同号查看当前进度，只有 READY 返回已完整发布的汇总。 */
	public RunView view(String id) {
		var owner = authorizedOwner();
		require(mapper.available(), UNAVAILABLE);
		return decode(mapper.readRun(owner, requestId(id)), RunView.class, MISSING);
	}

	/** 从已发布的同一快照核页内原件和总数。归属条件只影响原件筛选。 */
	public PageView<?> page(String id, PageRequest request) {
		var owner = authorizedOwner();
		require(mapper.available(), UNAVAILABLE);
		String runId = requestId(id);
		var filter = filter(request);
		var data = decode(mapper.readPage(owner, runId, filter), JsonNode.class, "报表尚未完成或已过期，请先查看报表状态");
		int total = data.path("total").intValue();
		require(runId.equals(data.path("runId").asText()) && data.path("rows").isArray() && data.path("total").isInt()
					&& total >= 0 && total <= MAX_PAGE_OFFSET && data.path("page").asInt() == filter.page()
					&& data.path("size").asInt() == filter.size()
					&& data.path("rows").size() == Math.max(0, Math.min(total - filter.offset(), filter.size())),
					"报表原件快照结构不完整");
		if ("ORIGINAL".equals(filter.kind())) {
			return pageView(runId, filter, data, OriginalRow.class);
		}
		return pageView(runId, filter, data, UnresolvedRow.class);
	}

	/** 短事务串行认领，随后在同一个 REPEATABLE READ 中生成并一次性发布汇总和原单。 */
	public void dispatchNext() {
		if (!mapper.available()) {
			return;
		}
		var shortTransaction = new TransactionTemplate(transactionManager);
		shortTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		shortTransaction.setTimeout(20);
		var job = shortTransaction.execute(status -> claim());
		if (job == null) {
			return;
		}
		try {
			var work = new TransactionTemplate(transactionManager);
			work.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
			work.setTimeout(150);
			work.executeWithoutResult(status -> publish(job));
		} catch (RuntimeException failure) {
			String reason = "报表生成未完成，请重新生成";
			if (failure instanceof CheckedException && failure.getMessage() != null && failure.getMessage().length() <= 500) {
				reason = failure.getMessage();
			}
			mapper.fail(job, reason);
			log.warn("期间首判报表生成失败，报表编号={}，异常类型={}", job.id(), failure.getClass().getSimpleName());
		}
	}

	private ClaimedJob claim() {
		if (!mapper.tryDispatchLock()) {
			return null;
		}
		mapper.exhaustExpiredLeases();
		mapper.purgeExpired();
		String token = UUID.randomUUID().toString();
		if (mapper.claim(token) == 0) {
			return null;
		}
		return decode(mapper.claimed(token), ClaimedJob.class, "报表认领未能回读");
	}

	private void publish(ClaimedJob job) {
		String observedAt = mapper.snapshotTime();
		var product = statistics.inspectReport(job.tenant(), job.factory(), job.product(), job.process(), timestamp(job.from()), timestamp(job.to()));
		var units = product.units().stream().map(unit -> new UnitSummary(unit.unit(), unit.state(), unit.totals(), unit.strictPendingCount(),
					unit.trend(), unit.groups(), unit.orders().stream().map(OrderNodeView::rows).mapToInt(List::size).sum())).toList();
		int expected = product.unresolvedCount() + units.stream().mapToInt(UnitSummary::originalCount).sum();
		int inserted = mapper.insertRows(job, QmsInspectionBasisJson.write(product));
		require(expected == inserted, "报表原件写入不完整或本次处理资格已失效");
		var summary = new PersistedSummary(observedAt, product.unresolvedCount(), units);
		require(mapper.finish(job, QmsInspectionBasisJson.write(summary)) == 1, "报表处理资格已过期，请重新生成");
	}

	private Owner authorizedOwner() {
		String factory = access.requireRead();
		return new Owner(TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId());
	}

	private RowFilter filter(PageRequest request) {
		require(request.page() >= 1 && request.size() >= 1 && request.size() <= MAX_PAGE_SIZE
					&& (long) (request.page() - 1) * request.size() < MAX_PAGE_OFFSET, "请在可用原件页范围内翻页");
		String kind = request.kind();
		require("ORIGINAL".equals(kind) || "UNRESOLVED".equals(kind), "请选择原件或待归属原件");
		String unit = code(request.unit());
		String dimension = code(request.dimension());
		String shift = code(request.shiftCode());
		String line = code(request.lineCode());
		String lineId = code(request.lineId());
		String order = code(request.orderCode());
		String node = code(request.routeNodeCode());
		require((order == null && node == null) || (order != null && node != null && NODE.matcher(node).matches()), "请同时选择原工单及工程节点");
		require(dimension == null || DIMENSIONS.contains(dimension), "报表班线筛选维度无效");
		boolean byShift = "SHIFT".equals(dimension) || "SHIFT_LINE".equals(dimension);
		boolean byLine = "LINE".equals(dimension) || "SHIFT_LINE".equals(dimension);
		require((byShift || shift == null) && (byLine || line == null && lineId == null)
					&& (line == null ? lineId == null : lineId != null && ID.matcher(lineId).matches()), "报表班次或原产线筛选不完整");
		require("ORIGINAL".equals(kind) ? unit != null : unit == null && order == null && dimension == null,
					"请选择与原件类别匹配的统计范围");
		return new RowFilter(kind, unit, request.day(), dimension, shift, line, lineId, order, node,
					request.page(), request.size(), (request.page() - 1) * request.size());
	}

	private String code(String input) {
		if (input == null || input.isEmpty()) {
			return null;
		}
		require(!input.isBlank() && input.length() <= 100 && input.equals(input.strip()), "报表筛选编码格式不正确");
		return input;
	}

	private LocalDateTime timestamp(String at) {
		require(at != null && at.length() == 19, "请填写有效的报工本地整秒时间");
		try {
			var result = LocalDateTime.parse(at, SECONDS);
			require(result.getYear() > 0, "请填写有效的报工本地整秒时间");
			return result;
		} catch (DateTimeParseException failure) {
			throw new CheckedException("请填写有效的报工本地整秒时间", failure);
		}
	}

	private String requestId(String id) {
		require(id != null && id.length() == 36, "报表请求编号无效");
		try {
			require(UUID.fromString(id).toString().equals(id), "报表请求编号无效");
			return id;
		} catch (IllegalArgumentException failure) {
			throw new CheckedException("报表请求编号无效", failure);
		}
	}

	private <T> T decode(String content, Class<T> type, String missing) {
		require(content != null, missing);
		return QmsInspectionBasisJson.read(content, type);
	}

	private <T> PageView<T> pageView(String id, RowFilter filter, JsonNode data, Class<T> type) {
		var rows = new ArrayList<T>();
		for (var row : data.path("rows")) {
			rows.add(QmsInspectionBasisJson.read(row.toString(), type));
		}
		return new PageView<>(id, data.path("total").intValue(), filter.page(), filter.size(), List.copyOf(rows));
	}

	/**
	 * @param kind 原件类别
	 * @param unit 已归属原单的冻结单位
	 * @param day 可选报工业务日
	 * @param dimension 可选的班次、产线或组合维度
	 * @param shiftCode 原派工班次，选定维度且为空时表示待归属
	 * @param lineCode 原产线编码，选定维度且为空时表示待归属
	 * @param lineId 已知产线的冻结主键文本
	 * @param orderCode 可选的原工单精确编码
	 * @param routeNodeCode 与所选工单一并筛选的工程稳定节点
	 * @param page 本次页码
	 * @param size 本页大小
	 */
	public record PageRequest(String kind, String unit, LocalDate day, String dimension, String shiftCode, String lineCode,
				String lineId, String orderCode, String routeNodeCode, int page, int size) {
	}

	/** 发布的汇总不含原件正文，页读使用同一事务保存的快照行。 */
	private record PersistedSummary(String observedAt, int unresolvedCount, List<UnitSummary> units) {
	}
}
