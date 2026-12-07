package com.kitex.mom.mdm.agent.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.agent.dto.MdmBomEcnEvidence;
import com.kitex.mom.mdm.agent.dto.MdmBomEcnEvidence.Difference;
import com.kitex.mom.mdm.agent.dto.MdmBomEcnEvidence.ReferenceSample;
import com.kitex.mom.mdm.entity.MdmBomEcnEntity;
import com.kitex.mom.mdm.service.impl.MdmBomEcnService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 将原 ECN 的冻结证据投影为有限的结构化调查来源。
 * 保留 MDM 原单和原工厂校验，读取不触发重新扫描、审批或任何领域写入。
 */
@Service
@RequiredArgsConstructor
public class MdmBomEcnEvidenceService {

	private static final String SCHEMA_VERSION = "BOM_ECN_IMPACT_V1";
	private static final String PARENT_DOMAIN = "MDM_PARENT_BOM";
	private static final List<String> SCAN_DOMAINS = List.of("PLAN_MRP", "MES_TASK", "MES_ORDER", "MES_MATERIAL_LIST");
	private static final int DIFFERENCE_LIMIT = 20;
	private static final int REFERENCE_LIMIT = 24;
	private static final int MAX_MATCHED_BOMS = 200;

	private final MdmAgentActualScopeAccess scopeAccess;
	private final MdmBomEcnService ecnService;
	private final ObjectMapper json;

	/**
	 * 按实名、租户、所选工厂及原 ECN 身份读取摘要。V2 只有各域完整扫描与冻结引用数一致时才返回精确计数。
	 *
	 * @param query 字符串原 ECN 主键及所选工厂
	 * @param factoryHeader 独立核对的实际工厂请求头
	 * @return 去除原始正文、个人信息及审批原因的冻结证据
	 */
	public MdmBomEcnEvidence read(MdmBomEcnEvidence.Query query, String factoryHeader) {
		require(query != null, "缺少工程变更证据查询");
		String factory = text(query.factoryCode());
		require(factory != null && !factory.isBlank() && Objects.equals(factory, factoryHeader),
				"工程变更查询必须匹配所选工厂请求头");
		Long id = positiveId(text(query.ecnId()));
		require(id != null, "工程变更主键必须为正整数文本");
		scopeAccess.require(factory, "read");
		Long tenantId = TenantContextHolder.getTenantId();
		MdmBomEcnEntity row = ecnService.detail(id);
		require(row != null && Objects.equals(row.getId(), id) && Objects.equals(row.getTenantId(), tenantId)
				&& Objects.equals(row.getFactoryCode(), factory), "工程变更与当前实名组织不一致");
		require(row.getTargetBomId() != null && row.getTargetBomId() > 0
				&& row.getSubmittedTime() != null && row.getEcnNo() != null && row.getProductCode() != null,
				"工程变更原单缺少必要标识或提交时间");
		return project(row, tenantId.toString());
	}

	/**
	 * 先核冻结版本及身份，再流式读取少量允许字段。大体积版本图、原始引用行和差异原文始终跳过。
	 */
	MdmBomEcnEvidence project(MdmBomEcnEntity row, String tenantId) {
		List<String> limitations = new ArrayList<>();
		List<String> dataGaps = new ArrayList<>();
		String payload = row.getSnapshotJson();
		FrozenHeader header = readHeader(payload);
		int evidenceVersion = header.evidenceVersion() == null ? 1 : header.evidenceVersion();
		require(evidenceVersion == 1 || evidenceVersion == 2, "尚不能识别原工程变更的冻结证据版本");
		boolean exact = evidenceVersion == 2;
		if (exact) {
			verifyHeader(header, row);
		} else {
			dataGaps.add("历史冻结引用未按精确 BOM 标识核定，引用计数及样本不参与影响判断。");
		}
		Projection projection = readProjection(payload, exact, row.getFactoryCode());
		Map<String, Integer> referenceCounts = Map.of();
		List<ReferenceSample> references = List.of();
		int referenceCount = 0;
		if (exact) {
			referenceCounts = projection.verifiedCounts();
			referenceCount = referenceCounts.values().stream().mapToInt(Integer::intValue).sum();
			references = projection.balancedSamples();
			limitations.add("引用为原申请冻结记录，当前生产与处置状态需在原业务单据核对。");
			if (referenceCount > references.size()) {
				limitations.add("引用总数包含各域完整扫描结果，样本仅展示部分原单。");
			}
		}
		if (projection.differenceCount > projection.differences.size()) {
			limitations.add("BOM 差异摘要仅展示部分差异项，原差异在工程变更单查看。");
		}
		return new MdmBomEcnEvidence(SCHEMA_VERSION, tenantId, row.getFactoryCode(), decimal(row.getId()),
				row.getEcnNo(), row.getProductCode(), decimal(row.getSourceBomId()), decimal(row.getTargetBomId()),
				row.getStatus(), row.getDisposition(), row.getFingerprint(), evidenceVersion,
				row.getSubmittedTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
				exact ? "FROZEN_V2" : "LEGACY_UNVERIFIED", projection.differenceCount, referenceCount,
				referenceCounts, List.copyOf(projection.differences), references, List.copyOf(limitations), List.copyOf(dataGaps));
	}

	private FrozenHeader readHeader(String payload) {
		if (payload == null || payload.isBlank()) {
			return new FrozenHeader(null, null, null, null, null, null);
		}
		try {
			FrozenHeader header = json.readValue(payload, FrozenHeader.class);
			require(header != null, "原工程变更的冻结证据缺少有效正文");
			return header;
		} catch (IOException exception) {
			throw new CheckedException("原工程变更的冻结证据无法解析，请回原单核对");
		}
	}

	private static void verifyHeader(FrozenHeader header, MdmBomEcnEntity row) {
		require(Objects.equals(header.targetBomId(), decimal(row.getTargetBomId()))
				&& Objects.equals(header.sourceBomId(), decimal(row.getSourceBomId()))
				&& Objects.equals(header.factoryCode(), row.getFactoryCode())
				&& Objects.equals(header.productCode(), row.getProductCode())
				&& row.getFingerprint() != null && row.getFingerprint().matches("[0-9a-fA-F]{64}")
				&& Objects.equals(header.fingerprint(), row.getFingerprint()), "冻结证据与原工程变更标识或指纹不一致");
	}

	private Projection readProjection(String payload, boolean exact, String factory) {
		Projection projection = new Projection(factory);
		if (payload == null || payload.isBlank()) {
			return projection;
		}
		try (JsonParser parser = json.createParser(payload)) {
			require(parser.nextToken() == JsonToken.START_OBJECT, "工程变更冻结证据格式异常");
			while (parser.nextToken() == JsonToken.FIELD_NAME) {
				String name = parser.currentName();
				parser.nextToken();
				if ("differences".equals(name)) {
					readDifferences(parser, projection);
				} else if (exact && "references".equals(name)) {
					readRows(parser, FrozenReference.class, projection::collectReference);
					projection.referencesRead = true;
				} else if (exact && "referenceScans".equals(name)) {
					readRows(parser, FrozenScan.class, projection::collectScan);
				} else {
					parser.skipChildren();
				}
			}
			require(parser.currentToken() == JsonToken.END_OBJECT && parser.nextToken() == null,
					"工程变更冻结证据正文范围异常");
			return projection;
		} catch (IOException exception) {
			throw new CheckedException("原工程变更的冻结证据无法安全解析，请回原单核对");
		}
	}

	private static void readDifferences(JsonParser parser, Projection projection) throws IOException {
		require(parser.currentToken() == JsonToken.START_ARRAY, "BOM 冻结差异格式异常");
		while (parser.nextToken() != JsonToken.END_ARRAY) {
			require(parser.currentToken() == JsonToken.START_OBJECT, "BOM 冻结差异项格式异常");
			projection.differenceCount++;
			if (projection.differences.size() == DIFFERENCE_LIMIT) {
				parser.skipChildren();
			} else {
				projection.differences.add(readDifference(parser));
			}
		}
	}

	/** 只根据前后项是否存在判断增删，原值不装入内存节点也不进入摘要。 */
	private static Difference readDifference(JsonParser parser) throws IOException {
		String item = null;
		boolean before = false;
		boolean after = false;
		while (parser.nextToken() == JsonToken.FIELD_NAME) {
			String name = parser.currentName();
			JsonToken value = parser.nextToken();
			if ("item".equals(name) && value == JsonToken.VALUE_STRING) {
				item = parser.getText();
			} else if ("before".equals(name)) {
				before = value != JsonToken.VALUE_NULL;
			} else if ("after".equals(name)) {
				after = value != JsonToken.VALUE_NULL;
			}
			parser.skipChildren();
		}
		require(parser.currentToken() == JsonToken.END_OBJECT && safeOptionalText(item) != null && (before || after),
				"BOM 冻结差异缺少原物料编码或变化依据");
		String changeType = before && after ? "MODIFIED" : before ? "REMOVED" : "ADDED";
		return new Difference(item, changeType);
	}

	private static <T> void readRows(JsonParser parser, Class<T> type, Consumer<T> consumer) throws IOException {
		require(parser.currentToken() == JsonToken.START_ARRAY, "原工程变更的精确引用格式异常");
		while (parser.nextToken() != JsonToken.END_ARRAY) {
			require(parser.currentToken() == JsonToken.START_OBJECT, "原工程变更的精确引用行格式异常");
			consumer.accept(parser.readValueAs(type));
		}
	}

	private static String text(JsonNode value) {
		return value == null || !value.isTextual() ? null : value.textValue();
	}

	private static Long positiveId(String text) {
		if (text == null || !text.matches("[1-9][0-9]{0,18}")) {
			return null;
		}
		try {
			return Long.parseLong(text);
		} catch (NumberFormatException exception) {
			return null;
		}
	}

	private static String decimal(Long value) {
		return value == null ? null : value.toString();
	}

	private static String safeOptionalText(String value) {
		if (value == null || value.isBlank() || value.length() > 256
				|| value.chars().anyMatch(Character::isISOControl)) {
			return null;
		}
		return value;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record FrozenHeader(String sourceBomId, String targetBomId, String factoryCode, String productCode,
			String fingerprint, Integer evidenceVersion) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record FrozenReference(String domain, String id, String number, String status, String factoryCode,
			String matchKind, List<String> matchedBomIds) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record FrozenScan(String domain, Integer referenceCount, Boolean complete) {
	}

	/** 各域只保留计数及最早一组样本，内存占用不随原冻结明细和其正文增长。 */
	private static final class Projection {
		private final Map<String, DomainReferences> domains = new LinkedHashMap<>();
		private final Map<String, Integer> scanCounts = new LinkedHashMap<>();
		private final List<Difference> differences = new ArrayList<>();
		private int differenceCount;
		private boolean referencesRead;
		private final String factory;

		private Projection(String factory) {
			this.factory = factory;
			SCAN_DOMAINS.forEach(domain -> domains.put(domain, new DomainReferences()));
			domains.put(PARENT_DOMAIN, new DomainReferences());
		}

		private void collectReference(FrozenReference row) {
			DomainReferences group = domains.get(row.domain());
			Long id = positiveId(row.id());
			require(group != null && id != null && id > group.lastId
					&& Objects.equals(factory, row.factoryCode()), "冻结引用存在未知来源、重复主键或跨工厂记录");
			boolean parent = PARENT_DOMAIN.equals(row.domain());
			List<String> matched = parent ? List.of() : row.matchedBomIds();
			require(parent || (("HEADER".equals(row.matchKind()) || "SNAPSHOT".equals(row.matchKind()))
					&& matched != null && !matched.isEmpty() && matched.size() <= MAX_MATCHED_BOMS
					&& matched.stream().allMatch(value -> positiveId(value) != null)),
					"冻结引用缺少精确 BOM 版本依据");
			group.lastId = id;
			group.count++;
			if (group.samples.size() < REFERENCE_LIMIT) {
				group.samples.add(new ReferenceSample(row.domain(), row.id(), safeOptionalText(row.number()),
						safeOptionalText(row.status()), parent ? "PARENT_BOM" : row.matchKind(), List.copyOf(matched)));
			}
		}

		private void collectScan(FrozenScan scan) {
			require(SCAN_DOMAINS.contains(scan.domain()) && Boolean.TRUE.equals(scan.complete())
					&& scan.referenceCount() != null && scan.referenceCount() >= 0
					&& scanCounts.putIfAbsent(scan.domain(), scan.referenceCount()) == null,
					"冻结引用的权威扫描台账不完整");
		}

		private Map<String, Integer> verifiedCounts() {
			require(referencesRead && scanCounts.size() == SCAN_DOMAINS.size() && differenceCount > 0,
					"冻结工程证据缺少完整差异或权威扫描");
			Map<String, Integer> result = new LinkedHashMap<>();
			domains.forEach((domain, group) -> {
				require(PARENT_DOMAIN.equals(domain) || Objects.equals(scanCounts.get(domain), group.count),
						"冻结引用数量与原扫描台账不一致");
				result.put(domain, group.count);
			});
			return result;
		}

		private List<ReferenceSample> balancedSamples() {
			List<ReferenceSample> result = new ArrayList<>();
			for (int index = 0; index < REFERENCE_LIMIT && result.size() < REFERENCE_LIMIT; index++) {
				for (DomainReferences group : domains.values()) {
					if (index < group.samples.size() && result.size() < REFERENCE_LIMIT) {
						result.add(group.samples.get(index));
					}
				}
			}
			return List.copyOf(result);
		}
	}

	private static final class DomainReferences {
		private long lastId;
		private int count;
		private final List<ReferenceSample> samples = new ArrayList<>();
	}
}
