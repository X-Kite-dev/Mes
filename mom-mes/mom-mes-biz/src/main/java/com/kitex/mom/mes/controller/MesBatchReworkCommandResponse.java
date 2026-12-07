package com.kitex.mom.mes.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.service.MesBatchReworkFinishOutcomeUnknownException;
import org.postgresql.util.PSQLException;
import org.springframework.core.NestedExceptionUtils;

import java.util.UUID;
import java.util.function.Supplier;

/** 统一批返工现场原动作的业务拒绝响应与结果待核语义。 */
final class MesBatchReworkCommandResponse {

	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.build();

	private MesBatchReworkCommandResponse() {
	}

	/** 调用已管理事务的服务，仅在明确拒绝且可核实原动作号时返回业务失败。 */
	static <T> R<T> execute(String raw, String actionLabel, Supplier<T> service) {
		try {
			return R.ok(service.get());
		} catch (RuntimeException failure) {
			String reason = businessRejection(failure);
			String actionId = reason == null ? null : originalAction(raw);
			if (actionId == null) {
				throw failure;
			}
			return R.failed(actionLabel + "未受理。" + reason + "。动作号 " + actionId);
		}
	}

	private static String businessRejection(RuntimeException failure) {
		if (failure instanceof MesBatchReworkFinishOutcomeUnknownException) {
			return null;
		}
		Throwable cause = NestedExceptionUtils.getMostSpecificCause(failure);
		String reason = null;
		if (failure instanceof CheckedException && failure == cause) {
			reason = failure.getMessage();
		} else if (cause instanceof PSQLException sql && "P0001".equals(sql.getSQLState())
				&& sql.getServerErrorMessage() != null) {
			reason = sql.getServerErrorMessage().getMessage();
		}
		return reason != null && !reason.isBlank() && reason.length() <= 500 ? reason : null;
	}

	/** 从严格请求中提取真实原号，重复字段或不完整报文不能用于确认拒绝。 */
	private static String originalAction(String raw) {
		if (raw == null || raw.isBlank() || raw.length() > 65_536) {
			return null;
		}
		try {
			String value = JSON.readTree(raw).path("actionId").textValue();
			return value != null && value.length() == 36 && UUID.fromString(value).toString().equals(value) ? value : null;
		} catch (JsonProcessingException | IllegalArgumentException invalid) {
			return null;
		}
	}
}
