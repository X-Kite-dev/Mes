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
import com.kitex.mom.mes.dto.MesBatchReworkFinishDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkFinishDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkFinishDTO.View;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkFinishMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.service.MesExecutionTemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;

import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.id;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.quantity;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.text;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.uuid;
import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 核对批返工已报余量、实际生产首段和正式完工凭证。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkFinishAuthority {

	private static final String READ = "mom_mes.batch_rework_finish_577(bigint,text,bigint,uuid)";
	private static final String BEGIN = "mom_mes.begin_batch_rework_finish_577(bigint,text,bigint,uuid,bigint,text,text,uuid,timestamp)";
	private static final String FINISH = "mom_mes.finish_batch_rework_finish_577(bigint,text,bigint,uuid,bigint)";
	private static final String INVALID = "批返工完工凭证与实际派工、开工或待复检产出不一致，请核对原动作";
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.withCoercionConfig(LogicalType.Integer, config -> config
					.setCoercion(CoercionInputShape.String, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail))
			.build();

	private final MesBatchReworkFinishMapper mapper;
	private final MesBatchReworkInputMapper capabilities;
	private final PermissionService permissions;
	private final MesExecutionTemplateService templates;

	/** 按已授权派工观察原开工后待报量，或查询已提交的正式完工。 */
	View read(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String actionId) {
		require(actionId == null || uuid(actionId), "批返工完工原动作号无效");
		requireAvailable(READ);
		String data = mapper.read(order.getTenantId(), order.getFactoryCode(), arrange.getId(), actionId);
		if (data == null) {
			return null;
		}
		View view = verified(order, operation, arrange, data);
		require(view.state() != State.PREPARED
				&& (actionId == null || view.state() == State.FINISHED && actionId.equals(view.actionId())), INVALID);
		return outcome(view, arrange);
	}

	/** 原动作移用已提交完工；新动作必须在原派工锁内确认全部实际产出后才能办理。 */
	View begin(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String raw,
			LocalDateTime finishTime, boolean mobile) {
		require(MesBatchReworkPlanAuthority.owns(order), "当前派工没有可完工的原批返工来源");
		require(assigned(arrange), "当前实名不是原派工指定执行员工");
		var contract = templates.contract(arrange);
		require(mobile ? Boolean.TRUE.equals(contract.getMobileAllowed()) : Boolean.TRUE.equals(contract.getStationAllowed()),
				"原派工冻结策略未开放当前工位或移动完工入口");
		require(raw != null && !raw.isBlank() && raw.length() <= 4096, "请提供本次完工和首次实际开工的动作号");
		Command command = decode(raw, Command.class, "批返工完工正文无效");
		require(command != null && uuid(command.actionId()) && uuid(command.expectedStartActionId()),
				"本次完工或原开工动作号无效");
		require(text(arrange.getActualWorksiteCode(), 100), "当前派工没有实际开工工位");
		var user = SecurityUtils.getUser();
		requireAvailable(BEGIN);
		View view = verified(order, operation, arrange, mapper.begin(order.getTenantId(), order.getFactoryCode(),
				arrange.getId(), command.actionId(), user.getId(), user.getUsername(), arrange.getActualWorksiteCode(),
				command.expectedStartActionId(), finishTime));
		require((view.state() == State.PREPARED || view.state() == State.FINISHED)
				&& command.actionId().equals(view.actionId()) && command.expectedStartActionId().equals(view.startActionId())
				&& user.getId().toString().equals(view.actorId()), INVALID);
		require(view.state() != State.PREPARED || finishTime.equals(time(view.finishedAt())), INVALID);
		return view;
	}

	/** 派工、工序、工单、工时及原待复检产出必须沿同一完工动作记账。 */
	View finish(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, View prepared) {
		requireAvailable(FINISH);
		View view = verified(order, operation, arrange, mapper.finish(order.getTenantId(), order.getFactoryCode(),
				arrange.getId(), prepared.actionId(), Long.parseLong(prepared.actorId())));
		require(view.state() == State.FINISHED && prepared.actionId().equals(view.actionId())
				&& prepared.startActionId().equals(view.startActionId()) && prepared.actorId().equals(view.actorId())
				&& prepared.segmentId().equals(view.segmentId()) && prepared.reportCount().equals(view.reportCount())
				&& time(prepared.finishedAt()).equals(time(view.finishedAt())), INVALID);
		return outcome(view, arrange);
	}

	/** 只在当前原派工员工可办理时给出执行资格；监督账号仍可按原号查回执。 */
	View outcome(View view, MesTaskArrangeEntity arrange) {
		var contract = templates.contract(arrange);
		boolean station = Boolean.TRUE.equals(contract.getStationAllowed());
		boolean mobile = Boolean.TRUE.equals(contract.getMobileAllowed());
		boolean allowed = view.state() == State.READY && (station || mobile) && assigned(arrange)
				&& permissions.hasPermission("mesProduceTask:finish");
		return view.withAccess(allowed, station, mobile);
	}

	private View verified(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String raw) {
		require(raw != null, INVALID);
		View view = decode(raw, View.class, INVALID);
		require(view != null && view.state() != null && !view.canFinish() && !view.stationAllowed() && !view.mobileAllowed()
				&& order.getTenantId().toString().equals(view.tenantId()) && order.getFactoryCode().equals(view.factoryCode())
				&& order.getId().toString().equals(view.workOrderId()) && order.getCode().equals(view.workOrderCode())
				&& operation.getId().toString().equals(view.operationId()) && operation.getCode().equals(view.operationCode())
				&& arrange.getId().toString().equals(view.arrangeId()) && arrange.getCode().equals(view.arrangeCode())
				&& uuid(view.startActionId()) && id(view.segmentId()) && text(view.unit(), 100)
				&& text(view.workerCode(), 100) && view.workerCode().equals(arrange.getWorkerCode())
				&& text(view.worksiteCode(), 100) && view.worksiteCode().equals(arrange.getActualWorksiteCode())
				&& view.worksiteCode().equals(arrange.getWorksiteCodes()), INVALID);
		BigDecimal total = quantity(view.quantity(), INVALID);
		BigDecimal reported = nonnegative(view.reportedQuantity());
		BigDecimal remaining = nonnegative(view.remainingQuantity());
		require(order.getNoticeNum() != null && total.compareTo(order.getNoticeNum()) == 0
				&& arrange.getNoticeNum() != null && total.compareTo(arrange.getNoticeNum()) == 0
				&& total.compareTo(reported.add(remaining)) == 0
				&& view.reportCount() != null && view.reportCount() >= 0
				&& BigDecimal.valueOf(view.reportCount()).compareTo(reported) <= 0
				&& (view.reportCount() != 0 || reported.signum() == 0)
				&& (view.state() == State.WAIT_REPORT) == (remaining.signum() > 0), INVALID);
		if (view.state() == State.FINISHED) {
			require(uuid(view.actionId()) && id(view.actorId()) && id(view.finishEventId())
					&& "PENDING".equals(view.qualityHandoffState())
					&& time(view.finishedAt()).equals(arrange.getFinishTime()), INVALID);
		} else {
			require(view.finishEventId() == null && view.qualityHandoffState() == null, INVALID);
			if (view.state() == State.PREPARED) {
				require(uuid(view.actionId()) && id(view.actorId()) && arrange.getStartTime() != null
						&& time(view.finishedAt()).isAfter(arrange.getStartTime()), INVALID);
			} else {
				require(view.actionId() == null && view.actorId() == null && view.finishedAt() == null, INVALID);
			}
		}
		return view;
	}

	private BigDecimal nonnegative(String value) {
		if (value != null && value.matches("0(?:\\.0+)?")) {
			return BigDecimal.ZERO;
		}
		return quantity(value, INVALID);
	}

	private LocalDateTime time(String value) {
		require(text(value, 50), INVALID);
		try {
			return LocalDateTime.parse(value);
		} catch (DateTimeParseException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
	}

	private boolean assigned(MesTaskArrangeEntity arrange) {
		var user = SecurityUtils.getUser();
		return user != null && user.getId() != null && user.getId() > 0
				&& text(user.getUsername(), 100) && user.getUsername().equals(arrange.getWorkerCode());
	}

	private void requireAvailable(String signature) {
		require(Boolean.TRUE.equals(capabilities.available(signature)), "批返工完工未就绪，请核对数据库第577节");
	}

	private <T> T decode(String raw, Class<T> type, String message) {
		try {
			return JSON.readValue(raw, type);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(message, invalid);
		}
	}
}
