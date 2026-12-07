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
import com.kitex.mom.mes.dto.MesBatchReworkStartDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkStartDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkStartDTO.View;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkStartMapper;
import com.kitex.mom.mes.service.MesExecutionTemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;

import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.id;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.quantity;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.text;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.uuid;

/** 核对真实签收、原工序、实际开工员工及生产首段的同事务凭证。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkStartAuthority {

	private static final String READ = "mom_mes.batch_rework_start_575(bigint,text,bigint,uuid)";
	private static final String BEGIN = "mom_mes.begin_batch_rework_start_575(bigint,text,bigint,uuid,bigint,text,text,uuid)";
	private static final String FINISH = "mom_mes.finish_batch_rework_start_575(bigint,text,bigint,uuid,bigint)";
	private static final String INVALID = "批返工开工回执与原派工、工位或实物签收不一致，请核对原动作";
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final MesBatchReworkStartMapper mapper;
	private final MesBatchReworkInputMapper capabilities;
	private final PermissionService permissions;
	private final MesExecutionTemplateService templates;

	/** 按已核真实的派工和工序回读；管理查询能看到同厂的原回执。 */
	View read(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String actionId) {
		require(actionId == null || uuid(actionId), "批返工开工原动作号无效");
		if (!MesBatchReworkPlanAuthority.owns(order)) {
			return null;
		}
		requireAvailable(READ);
		String raw = mapper.read(order.getTenantId(), order.getFactoryCode(), arrange.getId(), actionId);
		if (raw == null) {
			return null;
		}
		View view = verified(order, operation, arrange, raw);
		require(view.state() != State.PREPARED
				&& (actionId == null || view.state() == State.STARTED && actionId.equals(view.actionId())), INVALID);
		boolean allowed = view.state() == State.WAIT_START && assigned(arrange)
				&& permissions.hasPermission("mesProduceTask:start");
		return view.withAccess(allowed, mobileAllowed(arrange));
	}

	/** 开工锁内登记同一实际派工、工位签收及操作人。移动入口须沿冻结策略。 */
	View begin(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String raw,
			boolean mobile) {
		require(MesBatchReworkPlanAuthority.owns(order), "当前派工没有可开工的原批返工来源");
		require(assigned(arrange), "当前实名不是原派工指定执行员工");
		require(!mobile || mobileAllowed(arrange), "派工冻结模板未开放移动开工，请在原工位办理");
		require(raw != null && !raw.isBlank() && raw.length() <= 4096, "请提供原工位签收和本次开工动作");
		Command command = decode(raw, Command.class);
		require(command != null && uuid(command.actionId()) && uuid(command.stationActionId())
				&& text(command.worksiteCode(), 100)
				&& command.worksiteCode().equals(arrange.getActualWorksiteCode()), "批返工须在实际签收原工位开工");
		var user = SecurityUtils.getUser();
		requireAvailable(BEGIN);
		View view = verified(order, operation, arrange, mapper.begin(order.getTenantId(), order.getFactoryCode(),
				arrange.getId(), command.actionId(), user.getId(), user.getUsername(), command.worksiteCode(),
				command.stationActionId()));
		require((view.state() == State.PREPARED || view.state() == State.STARTED)
				&& command.actionId().equals(view.actionId()) && command.stationActionId().equals(view.stationActionId())
				&& user.getId().toString().equals(view.actorId()), INVALID);
		return view;
	}

	/** 对照本次真实生产首段及物料核验回读首次开工。 */
	View finish(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange,
			MesTaskExecutionSegmentEntity segment, View prepared) {
		requireAvailable(FINISH);
		View view = verified(order, operation, arrange, mapper.finish(order.getTenantId(), order.getFactoryCode(),
				arrange.getId(), prepared.actionId(), Long.parseLong(prepared.actorId())));
		require(view.state() == State.STARTED && prepared.actionId().equals(view.actionId())
				&& prepared.stationActionId().equals(view.stationActionId()) && prepared.actorId().equals(view.actorId())
				&& segment.getId() != null && segment.getId().toString().equals(view.segmentId())
				&& arrange.getMaterialGateRecordId() != null
				&& arrange.getMaterialGateRecordId().toString().equals(view.materialCheckId()), INVALID);
		return outcome(view, arrange);
	}

	/** 原号重试返回已提交回执及原派工的移动策略。 */
	View outcome(View view, MesTaskArrangeEntity arrange) {
		return view.withAccess(false, mobileAllowed(arrange));
	}

	private View verified(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String raw) {
		require(raw != null, INVALID);
		View view = decode(raw, View.class);
		require(view != null && view.state() != null && !view.canStart() && !view.mobileAllowed()
				&& order.getTenantId().toString().equals(view.tenantId()) && order.getFactoryCode().equals(view.factoryCode())
				&& order.getId().toString().equals(view.workOrderId()) && order.getCode().equals(view.workOrderCode())
				&& arrange.getId().toString().equals(view.arrangeId()) && arrange.getCode().equals(view.arrangeCode())
				&& operation.getId().toString().equals(view.operationId()) && operation.getCode().equals(view.operationCode())
				&& uuid(view.stationActionId()) && text(view.unit(), 100)
				&& text(view.workerCode(), 100) && view.workerCode().equals(arrange.getWorkerCode())
				&& text(view.worksiteCode(), 100) && view.worksiteCode().equals(arrange.getActualWorksiteCode())
				&& view.worksiteCode().equals(arrange.getWorksiteCodes()), INVALID);
		require(order.getNoticeNum() != null && arrange.getNoticeNum() != null
				&& order.getNoticeNum().compareTo(arrange.getNoticeNum()) == 0
				&& quantity(view.quantity(), INVALID).compareTo(arrange.getNoticeNum()) == 0, INVALID);
		require(view.state() == State.WAIT_START
				? view.actionId() == null && view.actorId() == null : uuid(view.actionId()) && id(view.actorId()), INVALID);
		if (view.state() == State.STARTED) {
			require(id(view.segmentId()) && id(view.materialCheckId()) && text(view.startedAt(), 50), INVALID);
			try {
				require(LocalDateTime.parse(view.startedAt()).equals(arrange.getStartTime()), INVALID);
			} catch (DateTimeParseException invalid) {
				throw new CheckedException(INVALID, invalid);
			}
		} else {
			require(view.segmentId() == null && view.materialCheckId() == null && view.startedAt() == null, INVALID);
		}
		return view;
	}

	private boolean assigned(MesTaskArrangeEntity arrange) {
		var user = SecurityUtils.getUser();
		return user != null && user.getId() != null && user.getId() > 0
				&& text(user.getUsername(), 100) && user.getUsername().equals(arrange.getWorkerCode());
	}

	private boolean mobileAllowed(MesTaskArrangeEntity arrange) {
		return Boolean.TRUE.equals(templates.contract(arrange).getMobileAllowed());
	}

	private void requireAvailable(String signature) {
		require(Boolean.TRUE.equals(capabilities.available(signature)), "批返工开工未就绪，请核对数据库第575节");
	}

	private <T> T decode(String raw, Class<T> type) {
		try {
			return JSON.readValue(raw, type);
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
