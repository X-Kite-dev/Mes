package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.dto.MdmToolingCandidateDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 在同一工单锁内，将 APS 冻结的逐件工装用量分给同一实际工序的派工。 */
final class MesDispatchToolingBudget {

	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
			.enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

	private static final String SHARE = "dispatchLifeUsage";
	private static final Set<String> USAGE_MODES = Set.of("PER_QUANTITY", "PER_HOUR", "FIXED");

	/** PostgreSQL/JSON 往返可能把 3.000000 输出为 3；同值的寿命和其余冻结字段按实际内容核对。 */
	private static final Comparator<JsonNode> SNAPSHOT_VALUES = (left, right) -> {
		if (left.isNumber() && right.isNumber()) {
			return left.decimalValue().compareTo(right.decimalValue());
		}
		return left.toString().compareTo(right.toString());
	};

	private final MesProduceTaskEntity operation;
	private final ObjectNode allocation;
	private final Map<String, String> modes = new LinkedHashMap<>();
	private final Map<String, BigDecimal> remaining;
	private BigDecimal unassigned;

	/** 从实际父工序的预占及其选中实物恢复预算；不能用今日工艺配置重算历史。 */
	MesDispatchToolingBudget(MesProduceTaskEntity operation) {
		this.operation = operation;
		unassigned = operation.getNoticeNum();
		allocation = object(operation.getToolingAllocationSnapshot());
		remaining = amounts(object(operation.getToolingLifeUsageSnapshot()), false);
		require(operation.getId() != null && operation.getTenantId() != null && unassigned != null
				&& unassigned.signum() > 0 && allocation.path("verified").asBoolean()
				&& allocation.path("selected").isArray(), "原工序缺少可核验的 APS 工装选择");
		for (JsonNode item : allocation.path("selected")) {
			JsonNode rule = item.path("requirementSnapshot");
			String code = item.path("toolingCode").asText();
			String mode = usageMode(rule.path("usageMode").asText(""));
			require(USAGE_MODES.contains(mode)
					&& !item.path("requirementId").isMissingNode() && rule.path("id").asLong(-1) > 0
					&& item.path("requirementId").asText().equals(rule.path("id").asText())
					&& operation.getTenantId().toString().equals(rule.path("tenantId").asText())
					&& Objects.equals(operation.getFactoryCode(), rule.path("factoryCode").asText())
					&& Objects.equals(operation.getRouteCode(), rule.path("processCode").asText())
					&& Objects.equals(operation.getProcessRouteCode(), rule.path("routeCode").asText())
					&& (operation.getSourceRouteNodeCode() == null
						|| operation.getSourceRouteNodeCode().equals(rule.path("routeNodeCode").asText()))
					&& modes.putIfAbsent(code, mode) == null, "APS 工装与原工序或计量规则不一致");
		}
		Map<String, BigDecimal> selected = amounts(allocation.path("lifeUsage"), false);
		require(remaining.keySet().equals(modes.keySet()) && selected.keySet().equals(modes.keySet())
				&& remaining.keySet().equals(Set.copyOf(Arrays.asList(operation.getPlannedToolingCodes().split(","))))
				&& remaining.entrySet().stream().allMatch(e -> e.getValue().compareTo(selected.get(e.getKey())) == 0),
				"原工序的工装选择、用量和计划实物不一致");
	}

	/** 已结算和仍占用的派工按原份额扣除；经过未执行退派的额度由调用方排除。 */
	void reserveExisting(MesTaskArrangeEntity row) {
		Map<String, BigDecimal> usage = checkedShare(operation, row);
		ObjectNode evidence = object(row.getToolingAllocationSnapshot());
		evidence.remove(SHARE);
		require(evidence.equals(SNAPSHOT_VALUES, allocation), "原派工工装凭证与当前工序预占不符，请核对原排程");
		require(remaining.keySet().equals(usage.keySet()), "原派工和当前工序的工装集合不一致");
		takeQuantity(row.getNoticeNum());
		usage.forEach((code, value) -> {
			BigDecimal balance = remaining.get(code).subtract(value);
			require(balance.signum() >= 0, "已有派工超出原工序工装预占，请核对原派工 " + row.getCode());
			remaining.put(code, balance);
		});
	}

	/** 固定次数随首份可用额度分配。按产量和加工工时计量的尾差随最后一份发放。 */
	void assign(MesTaskArrangeEntity row) {
		BigDecimal quantity = row.getNoticeNum();
		BigDecimal before = unassigned;
		takeQuantity(quantity);
		Map<String, BigDecimal> share = new LinkedHashMap<>();
		remaining.replaceAll((code, available) -> {
			BigDecimal value = available;
			if (!"FIXED".equals(modes.get(code)) && unassigned.signum() > 0) {
				value = available.multiply(quantity).divide(before, 6, RoundingMode.HALF_UP);
			}
			share.put(code, value);
			return available.subtract(value);
		});
		ObjectNode child = allocation.deepCopy();
		ObjectNode origin = child.putObject(SHARE);
		origin.put("operationId", operation.getId().toString());
		origin.put("quantity", quantity);
		origin.set("usage", JSON.valueToTree(share));
		row.setToolingAllocationSnapshot(child.toString());
		row.setToolingLifeUsageSnapshot(JSON.valueToTree(share).toString());
	}

	/** 扫码及完工沿派工出生份额核账。旧全量派工沿原合同，旧拆派要先核实原单。 */
	static Map<String, BigDecimal> checkedShare(MesProduceTaskEntity operation, MesTaskArrangeEntity row) {
		JsonNode marker = objectOrEmpty(row.getToolingAllocationSnapshot()).path(SHARE);
		if (marker.isMissingNode()) {
			require(row.getNoticeNum() != null && operation.getNoticeNum() != null
					&& row.getNoticeNum().compareTo(operation.getNoticeNum()) == 0,
					"旧拆派缺少工装寿命分配凭证，请核对原派工 " + row.getCode());
			return amounts(object(row.getToolingLifeUsageSnapshot()), false);
		}
		Map<String, BigDecimal> usage = amounts(object(row.getToolingLifeUsageSnapshot()), true);
		Map<String, BigDecimal> original = amounts(marker.path("usage"), true);
		require(operation.getId().toString().equals(marker.path("operationId").asText())
				&& marker.path("quantity").isNumber() && row.getNoticeNum() != null
				&& marker.path("quantity").decimalValue().compareTo(row.getNoticeNum()) == 0
				&& usage.keySet().equals(original.keySet())
				&& usage.entrySet().stream().allMatch(e -> e.getValue().compareTo(original.get(e.getKey())) == 0),
				"派工数量或逐件工装用量与原分配凭证不一致");
		return usage;
	}

	/** 识别带逐派工出生凭证的工装份额，整单与升级前无凭证的派工继续走原核账规则。 */
	static boolean hasShare(MesTaskArrangeEntity row) {
		return row.getPlannedToolingCodes() != null && !row.getPlannedToolingCodes().isBlank()
				&& row.getToolingAllocationSnapshot() != null && objectOrEmpty(row.getToolingAllocationSnapshot()).has(SHARE);
	}

	/** 从本次工序的原始选择取固定实物整单用量，正数与零份额的兄弟派工共用。 */
	static Map<String, BigDecimal> fixedUsage(MesProduceTaskEntity operation) {
		var budget = new MesDispatchToolingBudget(operation);
		Map<String, BigDecimal> result = new LinkedHashMap<>();
		budget.modes.forEach((code, mode) -> {
			if ("FIXED".equals(mode)) {
				result.put(code, budget.remaining.get(code));
			}
		});
		return result;
	}

	/** 次轮仅复核冻结选中的实物及要求，当前路线新增的要求不能重写原工序。 */
	static List<MdmToolingCandidateDTO> matchFrozenCandidates(MesProduceTaskEntity operation,
			List<MdmToolingCandidateDTO> live) {
		var budget = new MesDispatchToolingBudget(operation);
		Map<String, JsonNode> original = new LinkedHashMap<>();
		budget.allocation.path("selected").forEach(selected -> original.put(selected.path("toolingCode").asText(),
				selected.path("requirementSnapshot")));
		return live.stream().filter(candidate -> {
			JsonNode saved = original.get(candidate.getToolingCode());
			if (saved == null || !Objects.equals(candidate.getRequirementId(), saved.path("id").asLong(-1))) {
				return false;
			}
			var rule = candidate.getRequirementSnapshot();
			BigDecimal rate = Objects.requireNonNullElse(rule.getUsageValue(), BigDecimal.ONE);
			boolean needsDevice = Boolean.TRUE.equals(rule.getDeviceCompatibilityRequired());
			boolean mandatory = !Boolean.FALSE.equals(rule.getMandatory());
			return usageMode(rule.getUsageMode()).equals(budget.modes.get(candidate.getToolingCode()))
					&& rate.compareTo(frozenRate(saved)) == 0
					&& needsDevice == saved.path("deviceCompatibilityRequired").asBoolean()
					&& mandatory == saved.path("mandatory").asBoolean(true)
					&& Objects.requireNonNullElse(rule.getRequiredQuantity(), 1) == saved.path("requiredQuantity").asInt(1);
		}).toList();
	}

	private static String usageMode(String value) {
		return value == null || value.isBlank() ? "FIXED" : value.toUpperCase(Locale.ROOT);
	}

	private static BigDecimal frozenRate(JsonNode rule) {
		try {
			return new BigDecimal(rule.path("usageValue").asText("1"));
		} catch (NumberFormatException invalid) {
			throw new CheckedException("原工序冻结的工装计量费率无效", invalid);
		}
	}

	/** 核验局部重排对应的原 APS 选择，允许同一工序后来退派、补派。 */
	static void verifySource(MesProduceTaskEntity operation, MesTaskArrangeEntity row) {
		checkedShare(operation, row);
		ObjectNode evidence = object(row.getToolingAllocationSnapshot());
		evidence.remove(SHARE);
		require(evidence.equals(SNAPSHOT_VALUES, object(operation.getToolingAllocationSnapshot())), "派工寿命份额未引用本次 APS 预占");
	}

	/** JSON 数字的显示精度和字段顺序不构成工装预占变更。 */
	static boolean sameUsage(String before, String after) {
		return objectOrEmpty(before).equals(SNAPSHOT_VALUES, objectOrEmpty(after));
	}

	private void takeQuantity(BigDecimal quantity) {
		require(quantity != null && quantity.signum() > 0 && quantity.compareTo(unassigned) <= 0,
				"派工数量超出原工序工装预算的剩余数量");
		unassigned = unassigned.subtract(quantity);
	}

	private static Map<String, BigDecimal> amounts(JsonNode node, boolean allowZero) {
		require(node.isObject() && !node.isEmpty(), "工装寿命快照缺少逐件用量");
		Map<String, BigDecimal> result = new LinkedHashMap<>();
		node.fields().forEachRemaining(entry -> {
			JsonNode number = entry.getValue();
			require(!entry.getKey().isBlank() && (number.isNumber() || number.isTextual()), "工装实物编码或寿命数值无效");
			BigDecimal value;
			try {
				value = new BigDecimal(number.asText());
			} catch (NumberFormatException malformed) {
				throw new CheckedException("工装寿命用量不是有效十进制数", malformed);
			}
			require(value.signum() >= (allowZero ? 0 : 1) && value.stripTrailingZeros().scale() <= 6
					&& value.precision() - value.scale() <= 14, "工装寿命超出账本计量范围");
			result.put(entry.getKey(), value);
		});
		return result;
	}

	private static ObjectNode objectOrEmpty(String raw) {
		return raw == null || raw.isBlank() ? JSON.createObjectNode() : object(raw);
	}

	private static ObjectNode object(String raw) {
		try {
			if (raw != null && JSON.readTree(raw) instanceof ObjectNode parsed) {
				return parsed;
			}
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("工装预占快照无法解析，请核对原排程", invalid);
		}
		throw new CheckedException("原排程缺少工装预占快照");
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
