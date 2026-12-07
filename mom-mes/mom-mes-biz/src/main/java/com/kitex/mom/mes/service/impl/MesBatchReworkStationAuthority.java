package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.VerificationMode;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Check;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Line;
import com.kitex.mom.mes.dto.MesBatchReworkStationDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkStationDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkStationDTO.View;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkStationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;

import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.id;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.inventory;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.normalizeChecks;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.quantity;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.text;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.uuid;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.verifyChecks;

/** 只为已核实际派工开放到站接收原件，历史回执沿原人员、工位与凭证回读。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkStationAuthority {

	private static final String READ = "mom_mes.batch_rework_station_receipt_574(bigint,text,bigint,uuid)";
	private static final String BEGIN = "mom_mes.begin_batch_rework_station_574(bigint,text,bigint,uuid,bigint,text,text,jsonb)";
	private static final String FINISH = "mom_mes.finish_batch_rework_station_574(bigint,text,bigint,uuid,bigint)";
	private static final String INVALID = "派工与批返工到站接收原件不一致，请核对原动作";
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final MesBatchReworkStationMapper mapper;
	private final MesBatchReworkInputMapper capabilities;
	private final PermissionService permissions;

	/** 除原件同厂归属外，查询可以验证当前实名是否能办理该派工。 */
	View read(MesTaskEntity task, MesTaskArrangeEntity arrange, String actionId) {
		require(actionId == null || uuid(actionId), "到站接收原动作号无效");
		if (!MesBatchReworkPlanAuthority.owns(task)) {
			return null;
		}
		requireAvailable(READ);
		String raw = mapper.read(task.getTenantId(), task.getFactoryCode(), arrange.getId(), actionId);
		if (raw == null) {
			return null;
		}
		View view = verified(task, arrange, raw);
		require(view.state() != State.PREPARED && (actionId == null
				|| view.state() == State.RECEIVED && actionId.equals(view.actionId())), INVALID);
		return view.state() == State.WAIT_RECEIVE && assigned(arrange)
				&& permissions.hasPermission("mesProduceTask:receive") ? view.forAssignee() : view;
	}

	/** 在本次真实工单和派工锁内锁定被派到该工位的原件，不从客户端决定工厂或员工。 */
	View begin(MesTaskEntity task, MesTaskArrangeEntity arrange, String raw) {
		require(MesBatchReworkPlanAuthority.owns(task), "当前派工没有待接收的原批返工实物");
		require(assigned(arrange), "当前实名不是原派工指定执行员工");
		require(raw != null && !raw.isBlank() && raw.length() <= 65_536, "请完整提交实际工位及逐笔点收凭证");
		Command command = decode(raw, Command.class);
		require(command != null && uuid(command.actionId()) && text(command.worksiteCode(), 100)
				&& command.worksiteCode().equals(arrange.getWorksiteCodes()), "须在原派工指定工位按有效原动作签收");
		List<Check> checks = normalizeChecks(command.checks());
		String body = encode(checks);
		var user = SecurityUtils.getUser();
		requireAvailable(BEGIN);
		View view = verified(task, arrange, mapper.begin(task.getTenantId(),
				task.getFactoryCode(), arrange.getId(), command.actionId(), user.getId(), user.getUsername(),
				command.worksiteCode(), body));
		require((view.state() == State.PREPARED || view.state() == State.RECEIVED)
				&& command.actionId().equals(view.actionId()) && user.getId().toString().equals(view.actorId())
				&& new HashSet<>(checks).equals(new HashSet<>(normalizeChecks(view.checks()))), INVALID);
		return view;
	}

	/** 同一事务确认真实派工转换到原工位后回读永久原件。 */
	View finish(MesTaskEntity task, MesTaskArrangeEntity arrange, View prepared) {
		requireAvailable(FINISH);
		View view = verified(task, arrange, mapper.finish(task.getTenantId(), task.getFactoryCode(), arrange.getId(),
				prepared.actionId(), Long.parseLong(prepared.actorId())));
		require(view.state() == State.RECEIVED && prepared.actionId().equals(view.actionId())
				&& prepared.actorId().equals(view.actorId()) && prepared.inputs().equals(view.inputs())
				&& prepared.checks().equals(view.checks()), INVALID);
		return view;
	}

	private View verified(MesTaskEntity task, MesTaskArrangeEntity arrange, String raw) {
		require(raw != null, INVALID);
		View view = decode(raw, View.class);
		require(view != null && view.state() != null && !view.canReceive()
				&& task.getTenantId().toString().equals(view.tenantId()) && task.getFactoryCode().equals(view.factoryCode())
				&& task.getId().toString().equals(view.workOrderId()) && task.getCode().equals(view.workOrderCode())
				&& arrange.getId().toString().equals(view.arrangeId()) && arrange.getCode().equals(view.arrangeCode())
				&& view.dispatchRequestId() != null && view.dispatchRequestId().matches("[A-Za-z0-9_.:-]{8,100}")
				&& uuid(view.issueActionId()) && text(view.unit(), 100)
				&& text(view.workerCode(), 100) && view.workerCode().equals(arrange.getWorkerCode())
				&& text(view.worksiteCode(), 100) && view.worksiteCode().equals(arrange.getWorksiteCodes()), INVALID);
		verifyInputs(view, arrange.getNoticeNum());
		if (view.state() == State.WAIT_RECEIVE) {
			require(view.actionId() == null && view.actorId() == null && view.checks() == null, INVALID);
		} else {
			require(uuid(view.actionId()) && id(view.actorId()), INVALID);
			verifyChecks(normalizeChecks(view.checks()), inventory(view.inputs()));
		}
		if (view.state() != State.RECEIVED) {
			require(view.receivedAt() == null, INVALID);
		} else {
			require(text(view.receivedAt(), 50) && view.worksiteCode().equals(arrange.getActualWorksiteCode()), INVALID);
			try {
				OffsetDateTime.parse(view.receivedAt());
			} catch (DateTimeParseException invalid) {
				throw new CheckedException(INVALID, invalid);
			}
		}
		return view;
	}

	private void verifyInputs(View view, BigDecimal noticeQuantity) {
		require(view.inputs() != null && !view.inputs().isEmpty() && view.inputs().size() <= 50, INVALID);
		var stockIds = new HashSet<String>();
		BigDecimal sum = BigDecimal.ZERO;
		for (Line line : view.inputs()) {
			require(line != null && id(line.stockId()) && stockIds.add(line.stockId()) && id(line.originalStockId())
					&& id(line.reportId()) && view.unit().equals(line.unit()) && line.verificationMode() != null, INVALID);
			require(line.verificationMode() == VerificationMode.LABEL
					? text(line.verificationCode(), 200) : line.verificationCode() == null, INVALID);
			sum = sum.add(quantity(line.quantity(), INVALID));
		}
		require(sum.compareTo(quantity(view.quantity(), INVALID)) == 0 && noticeQuantity != null
				&& sum.compareTo(noticeQuantity) == 0, INVALID);
	}

	private boolean assigned(MesTaskArrangeEntity arrange) {
		var user = SecurityUtils.getUser();
		return user != null && user.getId() != null && user.getId() > 0
				&& text(user.getUsername(), 100) && user.getUsername().equals(arrange.getWorkerCode());
	}

	private void requireAvailable(String signature) {
		require(Boolean.TRUE.equals(capabilities.available(signature)), "批返工到站接收未就绪，请核对数据库第574节");
	}

	private <T> T decode(String raw, Class<T> type) {
		try {
			return JSON.readValue(raw, type);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
	}

	private String encode(List<Check> checks) {
		try {
			return JSON.writeValueAsString(checks);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
