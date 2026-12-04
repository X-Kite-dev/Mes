package com.kitex.mom.wms.service.bill;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.QuantityRange;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.ReportAllocation;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.ReportSources;
import com.kitex.mom.wms.entity.WmsInNoticeEntity;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 核对 MES 成品入库通知冻结的报工分配。原文只描述申请依据，不含某次实际收货的逐件归属。 */
public final class WmsReceiptReportSources {

	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
	private static final Pattern DIGEST = Pattern.compile("[a-f0-9]{64}");
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern QUANTITY = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final Set<String> AVAILABLE_STATES = Set.of("NOT_REQUIRED", "PARTIAL", "RELEASED");

	private WmsReceiptReportSources() {
	}

	/**
	 * 移动端已核对通知和全部明细的租户、工厂、仓库后，按管理端的冻结证据规则返回申请组成。
	 * 非 MES 成品来源不附加数据，缺失和多行旧原件仅提示待核，仍可办理原收货业务。
	 */
	public static ReportSources forMobileNotice(WmsInNoticeEntity notice) {
		if (!"product".equals(notice.getBillType()) || !"mes_task".equals(notice.getDocumentTable())) {
			return null;
		}
		if (notice.getDocumentId() == null || notice.getDocumentId() <= 0
				|| requestId(notice.getSourceRequestId()) == null || notice.getSourceRequestFingerprint() == null
				|| !notice.getSourceRequestFingerprint().matches("[a-fA-F0-9]{64}")) {
			return unknown("原 MES 入库申请待核");
		}
		var details = notice.getDetailList();
		if (details == null || details.size() != 1) {
			return unknown("原申请未能定位唯一成品通知明细");
		}
		var line = details.get(0);
		if (line.getMatCode() == null || line.getMatCode().isBlank()
				|| line.getMatUnit() == null || line.getMatUnit().isBlank()) {
			return unknown("原物料或单位待核");
		}
		return read(line.getSourceQualityEvidenceSnapshot(), line.getSourceQualityEvidenceFingerprint(),
				line.getSourceQualityTaskIds(), quantity(line.getNoticeInNum()), quantity(notice.getNoticeInNum()), null);
	}

	/** 通知实体沿用 Double，遇到旧库空值或非有限值时沿用待核分支。 */
	private static BigDecimal quantity(Double value) {
		return value != null && Double.isFinite(value) ? BigDecimal.valueOf(value) : null;
	}

	/** 提取 V1/V2 通知命名空间内的原 MES 请求号，排除只有前缀的历史记录。 */
	static String requestId(String source) {
		if (source != null) {
			for (String prefix : List.of("MES_TASK_IN_WMS_V2:", "MES_TASK_IN_WMS:")) {
				if (source.startsWith(prefix) && !source.substring(prefix.length()).isBlank()) {
					return source.substring(prefix.length());
				}
			}
		}
		return null;
	}

	/** 独立核报工集合、质检清单和精确申请量。旧通知缺原件时保留库存流水的独立核对结果。 */
	static ReportSources read(String snapshot, String fingerprint, String declaredTasks, BigDecimal lineQuantity,
			BigDecimal requested, BigDecimal verifiedNet) {
		if (snapshot == null && fingerprint == null && declaredTasks == null) {
			return unknown("原通知未留存报工分配");
		}
		if (snapshot == null || snapshot.length() > 1_000_000
				|| declaredTasks == null || declaredTasks.length() > 1_000_000
				|| !sha256(snapshot).equals(fingerprint)) {
			return unknown("报工分配原文缺失或指纹不符");
		}
		if (requested == null || lineQuantity == null || requested.signum() <= 0 || requested.compareTo(lineQuantity) != 0) {
			return unknown("通知与明细的申请量不一致");
		}
		try {
			JsonNode root = JSON.readTree(snapshot);
			if (root == null || !"MES_WMS_QMS_RECEIPT_EVIDENCE_V1".equals(root.path("version").asText())) {
				return unknown("报工分配版本或明细待核");
			}
			JsonNode reports = root.path("reports");
			if (!reports.isArray() || reports.isEmpty()) {
				return unknown("原通知缺少报工分配明细");
			}
			var declared = taskIds(JSON.readTree(declaredTasks));
			var referenced = new HashSet<String>();
			var reportIds = new HashSet<String>();
			var allocations = new ArrayList<ReportAllocation>();
			BigDecimal sum = BigDecimal.ZERO;
			for (JsonNode report : reports) {
				String id = positiveId(report.path("reportId"));
				String state = report.path("qualityQuantityStatus").asText("");
				Set<String> tasks = taskIds(report.path("qualityTaskIds"));
				String quantity = report.path("allocatedQuantity").asText("");
				if (!reportIds.add(id) || !AVAILABLE_STATES.contains(state)
						|| (!"NOT_REQUIRED".equals(state) && tasks.isEmpty())
						|| !DIGEST.matcher(report.path("qualityEvidenceFingerprint").asText("")).matches()
						|| !report.path("allocatedQuantity").isTextual() || quantity.length() > 650
						|| !QUANTITY.matcher(quantity).matches()) {
					return unknown("报工号、质量依据或分配量待核");
				}
				BigDecimal allocated = new BigDecimal(quantity);
				if (allocated.signum() <= 0) {
					return unknown("报工分配量须大于零");
				}
				referenced.addAll(tasks);
				sum = sum.add(allocated);
				allocations.add(new ReportAllocation(id, quantity, state, List.copyOf(tasks),
						netReceiptRange(allocated, requested, verifiedNet)));
			}
			if (!referenced.equals(declared) || sum.compareTo(requested) != 0) {
				return unknown("报工分配合计或质检任务与通知不一致");
			}
			return new ReportSources(List.copyOf(allocations), null);
		}
		catch (JsonProcessingException | IllegalArgumentException invalid) {
			return unknown("报工分配或质检任务格式待核");
		}
	}

	/**
	 * 分次实收和红冲流水只认原通知。先扣除其他报工最多能贡献的数量，得到本笔下限；
	 * 本笔上限同时受原分配和通知净实收限制。历史缺证时保留原分配，净实收显示待核。
	 */
	private static QuantityRange netReceiptRange(BigDecimal allocated, BigDecimal requested, BigDecimal net) {
		if (net == null || net.signum() < 0 || net.compareTo(requested) > 0) {
			return null;
		}
		BigDecimal otherReports = requested.subtract(allocated);
		BigDecimal lower = net.subtract(otherReports).max(BigDecimal.ZERO);
		BigDecimal upper = net.min(allocated);
		return new QuantityRange(lower.stripTrailingZeros().toPlainString(), upper.stripTrailingZeros().toPlainString());
	}

	/** 按原快照顺序保留任务号，重复、超出 MES 协议上限或非正长整型均无法核实。 */
	private static Set<String> taskIds(JsonNode ids) {
		if (ids == null || !ids.isArray() || ids.size() > 1000) {
			throw new IllegalArgumentException("无效的质检任务列表");
		}
		var result = new LinkedHashSet<String>();
		for (JsonNode id : ids) {
			if (!result.add(positiveId(id))) {
				throw new IllegalArgumentException("质检任务重复");
			}
		}
		return result;
	}

	private static String positiveId(JsonNode node) {
		String value = node.asText("");
		if ((!node.isIntegralNumber() && !node.isTextual()) || !ID.matcher(value).matches()) {
			throw new IllegalArgumentException("原件主键无效");
		}
		return Long.toString(Long.parseLong(value));
	}

	private static String sha256(String snapshot) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(snapshot.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("无法核对 SHA-256 指纹", unavailable);
		}
	}

	static ReportSources unknown(String reason) {
		return new ReportSources(List.of(), reason);
	}
}
