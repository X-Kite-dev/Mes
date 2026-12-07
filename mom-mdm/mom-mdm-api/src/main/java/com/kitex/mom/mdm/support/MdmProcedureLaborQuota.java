package com.kitex.mom.mdm.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.dto.MdmProcedureLaborQuotaDTO;

import java.math.BigDecimal;
import java.util.Locale;

/** 校验工序工时与人工定额的组合，维护、发布及消费沿用同一计量语义。 */
public final class MdmProcedureLaborQuota {

	private MdmProcedureLaborQuota() {
	}

	/** 核对同源工时原文、计量单位、标准人数及折算规则；任一必需字段不可复算时拒绝。 */
	public static void validate(MdmProcedureLaborQuotaDTO quota, JsonNode source) {
		if (quota == null || source == null || !people(quota.runPeople())) {
			throw new CheckedException("加工标准人数须为 1 至 999 人，并配置同一工序的标准工时");
		}
		boolean setup = quota.setupPeople() != null || quota.setupRule() != null;
		if (setup && (!people(quota.setupPeople()) || !("ONCE_PER_DISPATCH".equals(quota.setupRule())
				|| "PER_RECORDED_SETUP".equals(quota.setupRule())) || !positiveSeconds(source, "setupTime"))) {
			throw new CheckedException("准备定额须同时填写标准人数、计次规则及大于零的准备工时，支持秒、分、小时");
		}
		String rule = quota.runBasis();
		boolean perUnit = "PER_UNIT".equals(rule);
		if (!perUnit && !"PER_BASE_BATCH_PRORATED".equals(rule) && !"PER_BASE_BATCH_ROUND_UP".equals(rule)) {
			throw new CheckedException("请选择有效的加工定额折算规则");
		}
		var batch = source.path("activityBasicBatch");
		var unit = source.path("batchUnit");
		if (!batch.isNumber() || batch.decimalValue().signum() <= 0 || (perUnit && batch.decimalValue().compareTo(BigDecimal.ONE) != 0)
				|| !unit.isTextual() || unit.textValue().isBlank() || !positiveSeconds(source, "manualProcessingTime")) {
			throw new CheckedException("人工加工须有大于零的标准工时、活动基本批量和计量单位；按单位折算时基本批量须为 1");
		}
	}

	/** 从完整工程节点读取可选定额。历史未配置返回空，已声明的损坏原件拒绝使用。 */
	public static MdmProcedureLaborQuotaDTO read(JsonNode node) {
		if (!node.has("laborQuota")) {
			return null;
		}
		var value = node.get("laborQuota");
		if (!value.isObject() || value.size() != 4 || !value.has("setupPeople") || !value.has("setupRule")
				|| !value.path("runPeople").isIntegralNumber() || !value.path("runPeople").canConvertToInt()
				|| !value.path("runBasis").isTextual()
				|| (!value.get("setupPeople").isNull() && (!value.get("setupPeople").isIntegralNumber()
						|| !value.get("setupPeople").canConvertToInt()))
				|| (!value.get("setupRule").isNull() && !value.get("setupRule").isTextual())) {
			throw new CheckedException("原工程人工定额格式损坏");
		}
		return new MdmProcedureLaborQuotaDTO(value.get("setupPeople").isNull() ? null : value.get("setupPeople").intValue(),
				value.get("setupRule").textValue(), value.get("runPeople").intValue(), value.get("runBasis").textValue());
	}

	/** 仅将明确的秒、分、小时换算为秒；空、负值和不明单位返回空。 */
	public static BigDecimal seconds(BigDecimal value, String unit) {
		if (value == null || value.signum() < 0 || unit == null) {
			return null;
		}
		return switch (unit.strip().toUpperCase(Locale.ROOT)) {
			case "S", "SEC", "SECOND", "SECONDS", "秒" -> value;
			case "MIN", "MINUTE", "MINUTES", "分钟", "分" -> value.multiply(BigDecimal.valueOf(60));
			case "H", "HR", "HOUR", "HOURS", "小时" -> value.multiply(BigDecimal.valueOf(3600));
			default -> null;
		};
	}

	private static boolean positiveSeconds(JsonNode source, String key) {
		var value = source.path(key);
		return value.isNumber() && value.decimalValue().signum() > 0
				&& seconds(value.decimalValue(), source.path(key + "Unit").textValue()) != null;
	}

	private static boolean people(Integer value) {
		return value != null && value >= 1 && value <= 999;
	}
}
