package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesQualityStockProofEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWarehouseLiveStockEntity;
import com.kitex.mom.mes.mapper.MesInspectionEventStateMapper;
import com.kitex.mom.mes.mapper.MesPhysicalTransformQualityMapper;
import com.kitex.mom.mes.mapper.MesQmsInspectionCommandMapper;
import com.kitex.mom.mes.support.MesQualityEvidenceSupport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 以实际报工冻结和 MES 已应用的原检验事件核验转换来源的本地质量资格。 */
@Component
@RequiredArgsConstructor
class MesPhysicalTransformQualitySource {

	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
	private static final Set<String> PASSED_RESULTS = Set.of("QUALIFIED", "RELEASE", "RECEIVE", "EXEMPTION");
	private static final Set<String> RELEASE_EVENT_TYPES = Set.of("RESULT", "DISPOSITION", "EXEMPTION");
	private static final Set<String> CONTINUOUS_EVENT_TYPES = Set.of("CREATE", "APPEND", "RESULT", "DISPOSITION", "EXEMPTION");

	private final MesPhysicalTransformQualityMapper quality;
	private final MesQmsInspectionCommandMapper commands;
	private final MesInspectionRevisionHold holds;
	private final MesQualityGateSourceEvidence sources;
	private final MesInspectionEventProjection events;
	private final MesInspectionEventStateMapper eventRows;

	/**
	 * 返回一条可核对的阻断原因。冻结与执行会在原实物锁内重读同一校验。
	 * 本地通过只证明既有质量事实，持续占用的跨域授权由执行边界独立校验。
	 */
	String blockedReason(MesWarehouseLiveStockEntity stock, MesTaskReportEntity report) {
		try {
			verify(stock, report);
			return null;
		} catch (CheckedException | MesInspectionEventProjection.Conflict unavailable) {
			return unavailable.getMessage();
		}
	}

	private void verify(MesWarehouseLiveStockEntity stock, MesTaskReportEntity report) {
		require(Objects.equals(stock.getSourceReportId(), report.getId())
					&& Objects.equals(stock.getProduceTaskCode(), report.getProduceTaskCode())
					&& Objects.equals(stock.getMatUnit(), report.getReportUnit()), "库存与释放质量数量的原报工不一致");
		require(stock.getQualityDispositionReceiptId() == null && stock.getQualityOriginCaseId() == null
					&& stock.getQualityReleaseReceiptId() == null && stock.getSourceUnqualifiedReportId() == null
					&& stock.getProductionNgCaptureId() == null, "来源实物关联独立质量处置或退回，须核对原件可用余额");
		var quantity = MesReportOutputBalance.read(report);
		require(quantity.fullyReleased() && report.getQualityReleasedNum() != null && stock.getNum() != null
					&& stock.getNum().signum() > 0 && stock.getNum().compareTo(report.getQualityReleasedNum()) <= 0,
				"原报工有待判或判退数量，或实际允用量未核清");

		// 先校验原文哈希、独立任务集合及原报工关系，再使用 JSON 中冻结的判定字段。
		var references = MesQualityEvidenceSupport.reportTasks(report);
		JsonNode snapshot = original(report.getQualityEvidenceSnapshot());
		require(snapshot.path("passed").isBoolean()
					&& Objects.equals(report.getQualityGateMode(), snapshot.path("gateMode").textValue()),
				"缺少原报工有效的质量门快照");
		var operation = sources.parent(report.getProduceTaskCode());
		require(Objects.equals(operation.getTaskCode(), report.getTaskCode())
					&& Objects.equals(operation.getMatCode(), stock.getMatCode()), "质量依据与实际原工序或物料不一致");
		require(quality.localQualityCatalog() && Boolean.TRUE.equals(commands.installed()),
				"实物来源的永久报检及质量保全结构尚未就绪");
		require(!holds.held(report.getTaskCode()), "原生产工单存在质检修订或放行退回保全");
		require(!quality.unresolvedInspectionCommand(report.getTenantId(), report.getFactoryCode(), operation.getCode()),
				"原工序有未完成的质检发送或未核平的 QMS 回执");
		var generations = quality.generations(report.getTenantId(), report.getFactoryCode(), operation.getCode());

		if ("NOT_REQUIRED".equals(stock.getInspectionStatus())) {
			require("NOT_REQUIRED".equals(report.getQualityQuantityStatus()) && "NONE".equals(report.getQualityGateStatus())
						&& "REPORT".equals(snapshot.path("phase").textValue()) && "NONE".equals(report.getQualityGateMode())
						&& snapshot.path("passed").booleanValue()
						&& "0".equals(operation.getIsInspection()) && references.isEmpty() && generations.isEmpty(),
					"库存免检标签缺少实际原工序与报工冻结的免检依据，或原工序已有报检记录");
			return;
		}

		require("RELEASED".equals(report.getQualityQuantityStatus()) && "1".equals(operation.getIsInspection())
					&& Set.of("WARN", "BLOCK").contains(snapshot.path("gateMode").asText(""))
					&& "MES_QMS_EVIDENCE_V2".equals(snapshot.path("version").textValue())
					&& !references.isEmpty() && quality.inspectionApplicationCatalog() && quality.stockProofCatalog(),
				"已放行库存缺少实际需检工序或已应用的正式判定原件");
		require(generations.size() == references.size(), "原工序检验任务已变化，请核对全部已应用判定");

		Long releaseEvent = stockReleaseEvent(stock, report);
		boolean requiresStockProof = !snapshot.path("passed").booleanValue();
		boolean verifiedStockProof = false;
		var facts = qualityFacts(snapshot);
		Set<Long> uniqueTasks = new HashSet<>();
		for (var generation : generations) {
			var fact = facts.get(generation.getId());
			require(fact != null && generation.getInspectionId() != null && uniqueTasks.add(generation.getInspectionId()),
					"原工序检验任务重复、未生成或不在报工冻结任务中");
			var verification = verifyReleased(generation, fact, report, releaseEvent);
			requiresStockProof |= verification.requiresStockProof();
			verifiedStockProof |= verification.verifiedStockProof();
		}
		require((releaseEvent == null && !requiresStockProof) || verifiedStockProof,
				"库存实际放行凭证与原报工的连续已应用判定无法核对");
	}

	/** 晚到放行使用精确实物的永久转换凭证，不从同工序其他库存分摊允用量。 */
	private Long stockReleaseEvent(MesWarehouseLiveStockEntity stock, MesTaskReportEntity report) {
		var proofs = quality.releaseProof(report.getTenantId(), report.getFactoryCode(), report.getId(), stock.getId());
		if (proofs.isEmpty()) {
			return null;
		}
		require(proofs.size() == 1, "同一实物存在重复质量库存转换凭证");
		MesQualityStockProofEntity proof = proofs.get(0);
		require("QUALITY_STOCK_V1".equals(proof.getProofVersion()) && "0".equals(proof.getDelFlag())
					&& "RELEASED".equals(proof.getAfterInspectionStatus()) && "0".equals(proof.getAfterLockStatus())
					&& Objects.equals(proof.getProduceTaskCode(), report.getProduceTaskCode())
					&& Objects.equals(proof.getMatCode(), stock.getMatCode()) && Objects.equals(proof.getMatUnit(), stock.getMatUnit())
					&& Objects.equals(proof.getMatBarcode(), stock.getMatBarcode()) && Objects.equals(proof.getMatBatch(), stock.getMatBatch())
					&& proof.getQuantity() != null && proof.getQuantity().compareTo(stock.getNum()) >= 0
					&& proof.getInspectionEventId() != null && proof.getInspectionEventId() > 0,
				"原库存放行凭证的实物身份、数量或实际判定原件不完整");
		return proof.getInspectionEventId();
	}

	/** 沿原 QMS 任务核对晚到判定。已收到未应用的后件和活动退回由当前正式投影阻断。 */
	private Verification verifyReleased(MesInspectionGenRecordEntity record, JsonNode fact, MesTaskReportEntity report,
			Long releaseEvent) {
		require(record.getInspectionId().equals(fact.path("inspectionId").longValue())
					&& "1".equals(record.getGenFlag()) && Objects.equals(record.getTaskCode(), report.getTaskCode())
					&& Objects.equals(record.getSourceRequestId(), fact.path("sourceRequestId").textValue())
					&& Objects.equals(record.getInspectionType(), fact.path("inspectionType").textValue()),
				"原报工任务与实际 QMS 任务、工序、报检原号不一致");
		var applied = events.resolve(record, true, null, null, null);
		require(applied != null && "ACTIVE".equals(applied.status()) && applied.task() != null,
				applied == null || applied.message() == null ? "原检验判定尚未应用" : applied.message());
		var task = applied.task();
		String result = Objects.toString(task.getResult(), "");
		boolean quantityRelease = "UN_QUALIFIED".equals(result) && task.getUsableNum() != null
				&& task.getUsableNum() > 0 && task.getNum() != null && task.getNum().equals(task.getHandleNum());
		require("FINISHED".equals(task.getStatus()) && (PASSED_RESULTS.contains(result) || quantityRelease),
				"原检验仍待判、未结束处置或已判退");
		var original = eventRows.original(applied.eventId(), record.getTenantId(), record.getFactoryCode());
		require(original != null && RELEASE_EVENT_TYPES.contains(Objects.toString(original.getEventType(), "")),
				"原检验事件不是有效放行判定，退回实物须沿原处置办理");
		long frozenSequence = frozenSequence(fact);
		boolean matchesFrozen = "PASSED".equals(fact.path("gateStatus").textValue())
				&& "ACTIVE".equals(fact.path("qualityEventState").textValue())
				&& Objects.equals(task.getResult(), fact.path("inspectionResult").textValue())
				&& applied.eventId().equals(fact.path("qualityEventId").longValue())
				&& applied.sequence().equals(frozenSequence)
				&& Objects.equals(applied.fingerprint(), fact.path("qualityEventFingerprint").textValue());
		if (matchesFrozen && releaseEvent == null) {
			return new Verification(false, false);
		}
		return new Verification(!matchesFrozen || quantityRelease,
				verifyAppliedChain(record, fact, applied, frozenSequence, releaseEvent));
	}

	private long frozenSequence(JsonNode fact) {
		var sequence = fact.path("qualityEventSequence");
		if (sequence.isIntegralNumber() && sequence.canConvertToLong() && sequence.longValue() > 0) {
			require(Set.of("ACTIVE", "PENDING").contains(fact.path("qualityEventState").asText("")),
					"原报工冻结的质量应用状态无法衔接");
			return sequence.longValue();
		}
		require("PENDING".equals(fact.path("qualityEventState").textValue()) && !fact.hasNonNull("qualityEventId")
					&& !fact.hasNonNull("qualityEventFingerprint"), "原报工缺少可衔接的检验应用锚点");
		return 0;
	}

	/** 核对冻结锚点和实际放行原件至当前应用头的连续前驱，退回与取消不能经过此通道。 */
	private boolean verifyAppliedChain(MesInspectionGenRecordEntity record, JsonNode fact,
			MesInspectionEventProjection.Resolution applied, long frozenSequence, Long releaseEvent) {
		long first = Math.max(1, frozenSequence);
		if (releaseEvent != null) {
			var origin = eventRows.original(releaseEvent, record.getTenantId(), record.getFactoryCode());
			if (origin != null && record.getId().equals(origin.getGenRecordId())) {
				require(record.getInspectionId().equals(origin.getTaskId()) && origin.getSequenceNo() != null
							&& origin.getSequenceNo() > 0 && RELEASE_EVENT_TYPES.contains(Objects.toString(origin.getEventType(), "")),
						"库存转换凭证未连接到原检验的放行事件");
				first = Math.min(first, origin.getSequenceNo());
			}
		}
		require(applied.sequence() >= first && applied.sequence() >= frozenSequence, "报工冻结的质量应用顺序超过现有原件");
		int expectedSize = Math.toIntExact(applied.sequence() - first + 1);
		var chain = eventRows.applicationSummariesPage(record.getId(), record.getTenantId(), record.getFactoryCode(),
				first - 1, expectedSize + 1);
		require(chain.size() == expectedSize, "原检验的正式应用链不连续");
		boolean foundRelease = false;
		Long previousId = null;
		String previousFingerprint = null;
		long expectedSequence = first;
		for (var link : chain) {
			require(link.getAppliedAt() != null && Long.valueOf(expectedSequence).equals(link.getSequenceNo())
						&& CONTINUOUS_EVENT_TYPES.contains(Objects.toString(link.getEventType(), "")),
					"原检验有断链、撤回或退回事件，须核对正式处置");
			if (expectedSequence == 1) {
				require("CREATE".equals(link.getEventType()) && link.getPreviousEventId() == null
							&& link.getPreviousFingerprint() == null, "原检验链缺真实创建原件");
			} else if (previousId != null) {
				require(previousId.equals(link.getPreviousEventId()) && Objects.equals(previousFingerprint, link.getPreviousFingerprint()),
						"原检验正式应用的前件与指纹不连续");
			}
			if (expectedSequence == frozenSequence) {
				require(link.getEventId().equals(fact.path("qualityEventId").longValue())
							&& Objects.equals(link.getEventFingerprint(), fact.path("qualityEventFingerprint").textValue()),
						"原检验链与报工冻结锚点不一致");
			}
			foundRelease |= Objects.equals(releaseEvent, link.getEventId());
			previousId = link.getEventId();
			previousFingerprint = link.getEventFingerprint();
			expectedSequence++;
		}
		require(applied.eventId().equals(previousId) && Objects.equals(applied.fingerprint(), previousFingerprint),
				"原检验应用链与当前有效判定不一致");
		return foundRelease;
	}

	/** 记录当前判定是否需要逐行实物凭证，以及本检验是否确实包含该原件。 */
	private record Verification(boolean requiresStockProof, boolean verifiedStockProof) {
	}

	private Map<Long, JsonNode> qualityFacts(JsonNode snapshot) {
		Map<Long, JsonNode> facts = new HashMap<>();
		for (var fact : snapshot.path("tasks")) {
			var recordId = fact.path("recordId");
			require(recordId.isIntegralNumber() && recordId.canConvertToLong() && recordId.longValue() > 0
						&& facts.putIfAbsent(recordId.longValue(), fact) == null, "原报工冻结的检验生成记录缺失或重复");
		}
		return facts;
	}

	private JsonNode original(String snapshot) {
		try {
			return JSON.readTree(snapshot);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("原报工冻结的质量判定无法解析");
		}
	}

	private void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
