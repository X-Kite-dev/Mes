package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.VerificationMode;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Line;
import com.kitex.mom.mes.dto.MesBatchReworkIssueDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkIssueDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkIssueDTO.View;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkIssueMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** 读取原实物占用回执，保证批准和下达绑定到实际工单、操作者和本轮接收。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkIssueAuthority {

	private static final String READ = "mom_mes.batch_rework_issue_572(bigint,text,bigint,uuid)";
	private static final String BEGIN = "mom_mes.begin_batch_rework_issue_572(bigint,text,bigint,uuid,bigint,uuid,bigint)";
	private static final String FINISH = "mom_mes.finish_batch_rework_issue_572(bigint,text,bigint,uuid,bigint)";
	private static final String INVALID = "批返工下达原件或回执与工单不符，请核对原动作";
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern QUANTITY = Pattern.compile("[0-9]{1,4}(?:\\.0{1,12})?");
	private static final String NIL_UUID = "00000000-0000-0000-0000-000000000000";
	private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(5000);
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final MesBatchReworkIssueMapper mapper;
	private final MesBatchReworkInputMapper inputMapper;

	/** 当前租户实际工厂已验证，普通生产工单不读取批返工证据。 */
	View read(MesTaskEntity task, String actionId) {
		require(actionId == null || uuid(actionId), "批返工下达动作号无效");
		if (!MesBatchReworkPlanAuthority.owns(task)) {
			return null;
		}
		String raw;
		try {
			requireAvailable(READ);
			raw = mapper.read(task.getTenantId(), task.getFactoryCode(), task.getId(), actionId);
		} catch (DataAccessException failure) {
			throw new CheckedException("暂时无法查询批返工下达，请稍后重试", failure);
		}
		if (raw == null) {
			return null;
		}
		View view = verified(task, raw);
		require(view.state() != State.PREPARED && (actionId == null
				|| view.state() == State.ISSUED && actionId.equals(view.actionId())), INVALID);
		return view;
	}

	/** 在已持父单和生产根锁的同一事务登记原件占用，不允许从普通工单路径调用。 */
	View begin(MesTaskEntity task, Command command) {
		require(MesBatchReworkPlanAuthority.owns(task) && "REWORK".equals(task.getResourceType()),
				"当前工单没有可下达的质量批返工来源");
		require(command != null && uuid(command.actionId()) && uuid(command.inputActionId()) && id(command.planId()),
				"下达须提供有效原动作、实物接收号和已批准方案");
		long actor = SecurityUtils.getUser().getId();
		require(actor > 0, "批返工下达须由已认证的人员提交");
		requireAvailable(BEGIN);
		String raw = mapper.begin(task.getTenantId(), task.getFactoryCode(), task.getId(),
				command.actionId(), actor, command.inputActionId(), Long.parseLong(command.planId()));
		View view = verified(task, raw);
		require((view.state() == State.PREPARED || view.state() == State.ISSUED)
				&& command.actionId().equals(view.actionId()) && command.inputActionId().equals(view.inputActionId())
				&& command.planId().equals(view.planId()) && Long.toString(actor).equals(view.actorId()), INVALID);
		return view;
	}

	/** 等待实际工序写入后核对返回的首笔永久回执。 */
	View finish(MesTaskEntity task, View prepared) {
		requireAvailable(FINISH);
		String raw = mapper.finish(task.getTenantId(), task.getFactoryCode(), task.getId(),
				prepared.actionId(), Long.parseLong(prepared.actorId()));
		View view = verified(task, raw);
		require(view.state() == State.ISSUED && prepared.actionId().equals(view.actionId())
				&& prepared.inputActionId().equals(view.inputActionId()) && prepared.planId().equals(view.planId())
				&& prepared.actorId().equals(view.actorId()) && prepared.inputs().equals(view.inputs()), INVALID);
		return view;
	}

	private View verified(MesTaskEntity task, String raw) {
		require(raw != null, INVALID);
		View view;
		try {
			view = JSON.readValue(raw, View.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
		require(view != null && view.state() != null && task.getTenantId().toString().equals(view.tenantId())
				&& task.getFactoryCode().equals(view.factoryCode()) && task.getId().toString().equals(view.workOrderId())
				&& Objects.equals(task.getCode(), view.workOrderCode()) && Objects.equals(task.getReworkRequestId(), view.requestId())
				&& text(view.unit(), 100), INVALID);
		boolean hasPlan = view.state() == State.READY || view.state() == State.PREPARED || view.state() == State.ISSUED;
		boolean hasAction = view.state() == State.PREPARED || view.state() == State.ISSUED;
		require(hasPlan ? id(view.planId()) : view.planId() == null, INVALID);
		require(view.state() == State.WAIT_INPUT ? view.inputActionId() == null : uuid(view.inputActionId()), INVALID);
		require(hasAction ? uuid(view.actionId()) && id(view.actorId()) : view.actionId() == null && view.actorId() == null,
				INVALID);
		if (view.state() == State.ISSUED) {
			require(id(view.operationId()) && text(view.operationCode(), 100) && text(view.issuedAt(), 50), INVALID);
			try {
				OffsetDateTime.parse(view.issuedAt());
			} catch (DateTimeParseException invalid) {
				throw new CheckedException(INVALID, invalid);
			}
		} else {
			require(view.operationId() == null && view.operationCode() == null && view.issuedAt() == null, INVALID);
		}
		verifyInputs(view, task.getNoticeNum());
		return view;
	}

	private void verifyInputs(View view, BigDecimal orderQuantity) {
		require(view.inputs() != null && !view.inputs().isEmpty() && view.inputs().size() <= 50, INVALID);
		var stocks = new HashSet<String>();
		BigDecimal sum = BigDecimal.ZERO;
		for (Line input : view.inputs()) {
			require(input != null && id(input.stockId()) && stocks.add(input.stockId()) && id(input.originalStockId())
					&& id(input.reportId()) && view.unit().equals(input.unit()) && input.verificationMode() != null, INVALID);
			require(input.verificationMode() == VerificationMode.LABEL
					? text(input.verificationCode(), 200) : input.verificationCode() == null, INVALID);
			sum = sum.add(quantity(input.quantity()));
		}
		require(sum.compareTo(quantity(view.quantity())) == 0 && orderQuantity != null
				&& sum.compareTo(orderQuantity) == 0, INVALID);
	}

	private void requireAvailable(String signature) {
		Boolean available = inputMapper.available(signature);
		require(available != null, "批返工下达尚未开通，请核对数据库第572节");
		require(available, "当前服务缺少批返工下达的数据库执行权限");
	}

	private static BigDecimal quantity(String value) {
		require(value != null && QUANTITY.matcher(value).matches(), INVALID);
		BigDecimal number = new BigDecimal(value);
		require(number.signum() > 0 && number.compareTo(MAX_QUANTITY) <= 0, INVALID);
		return number;
	}

	private static boolean id(String value) {
		return value != null && ID.matcher(value).matches()
				&& (value.length() < 19 || value.compareTo(Long.toString(Long.MAX_VALUE)) <= 0);
	}

	private static boolean uuid(String value) {
		if (value == null || value.length() != 36 || NIL_UUID.equals(value)) {
			return false;
		}
		try {
			return UUID.fromString(value).toString().equals(value);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static boolean text(String value, int size) {
		return value != null && !value.isBlank() && value.equals(value.strip())
				&& value.codePointCount(0, value.length()) <= size && value.codePoints().noneMatch(Character::isISOControl);
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
