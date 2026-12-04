package com.kitex.mom.qms.dto.inspection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Set;

/** 工序放行退回的正式检验事件。申请、历史和事件共用申请号，实物凭证由同号 MES 回执指纹引用。 */
public final class QmsProcedureReturnContract {
	public static final String ACTION = "DISP_RETURN";

	private QmsProcedureReturnContract() {
	}

	/** 识别普通检验、正向处置和退回各自的载荷版本。调用方另外核对允许的动作集合。 */
	public static int schemaVersion(String action) {
		return switch (action) {
			case ACTION -> 3;
			case "DISPOSITION" -> 2;
			default -> 1;
		};
	}

	/** 核对申请身份、实物回执指纹和原任务快照；退回只改变处置余额、处置类型和判定状态。 */
	public static void validate(JsonNode event) {
		JsonNode before = event.path("beforeSource");
		JsonNode after = event.path("source");
		QmsProcedureDispositionContract.validateSource(before);
		QmsProcedureDispositionContract.validateSource(after);
		var caseId = event.path("caseId").asText("");
		if (event.path("schemaVersion").asInt() != 3 || !ACTION.equals(event.path("eventType").textValue())
				|| !"PROCEDURE".equals(event.path("inspectionType").textValue()) || !caseId.matches("[1-9][0-9]{0,18}")
				|| !caseId.equals(event.path("eventId").textValue()) || !caseId.equals(event.path("historyId").textValue())
				|| !event.path("receiptId").asText("").matches("[1-9][0-9]{0,18}")
				|| !event.path("actorId").asText("").matches("[1-9][0-9]{0,18}")
				|| !event.path("issuedBy").asText("").matches("[1-9][0-9]{0,18}")
				|| !event.path("recordedBy").isTextual() || event.get("recordedBy").textValue().isBlank()
				|| !event.path("mesPostingFingerprint").asText("").matches("[0-9a-f]{64}")) {
			throw new IllegalArgumentException("质量退回缺少同一申请和实物回执依据");
		}
		var quantity = event.path("quantity");
		var remaining = event.path("receiptRemaining");
		int usable = after.get("usableNum").intValue();
		int prior = before.get("usableNum").intValue();
		if (!quantity.isIntegralNumber() || !quantity.canConvertToInt() || quantity.intValue() <= 0
				|| !remaining.isIntegralNumber() || !remaining.canConvertToInt() || remaining.intValue() < 0
				|| prior != before.get("handleNum").intValue() || prior > before.get("num").intValue()
				|| usable < 0 || usable != after.get("handleNum").intValue() || (long) usable + quantity.intValue() != prior
				|| remaining.intValue() > usable || !"UNHANDLED".equals(after.path("status").textValue())
				|| !"UN_QUALIFIED".equals(after.path("result").textValue())) {
			throw new IllegalArgumentException("质量退回数量与原任务不平");
		}
		String kinds = after.path("handleResult").asText("");
		if (usable == 0 ? !kinds.isEmpty() : !Set.of("RELEASE", "CONCESSION", "CONCESSION,RELEASE").contains(kinds)) {
			throw new IllegalArgumentException("质量退回的剩余处置类型与可用量不符");
		}
		ObjectNode expected = before.deepCopy();
		for (String field : List.of("usableNum", "handleNum", "handleResult", "status", "result")) {
			expected.set(field, after.get(field));
		}
		if (!expected.equals(after)) {
			throw new IllegalArgumentException("质量退回改变了原报检来源或检验数量");
		}
	}
}
