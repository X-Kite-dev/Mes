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
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO.Part;
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO.View;
import com.kitex.mom.mes.dto.MesExecutionContractDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.enums.WorksiteTypeEnum;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkReportMapper;
import com.kitex.mom.mes.service.MesExecutionTemplateService;
import com.kitex.mom.mes.util.MesWorksiteTriggerProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.id;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.quantity;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.text;
import static com.kitex.mom.mes.service.impl.MesBatchReworkInputService.uuid;
import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 沿真实开工冻结来源份额，并核对正式报工、待复检产出和实际库存扣减。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkReportAuthority {

	private static final String READ = "mom_mes.batch_rework_report_576(bigint,text,bigint,uuid)";
	private static final String BEGIN =
			"mom_mes.begin_batch_rework_report_576(bigint,text,bigint,uuid,bigint,text,text,uuid,numeric,jsonb)";
	private static final String FINISH = "mom_mes.finish_batch_rework_report_576(bigint,text,bigint,uuid,bigint)";
	private static final String INVALID = "批返工报工回执与原开工、派工或实物份额不一致，请核对原动作";
	private static final String INVALID_PARTS = "请按原判退库存凭证选择正整数报工份额，每个来源仅可选择一次";
	private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(5000);
	private static final int MAX_PARTS = 50;
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final MesBatchReworkReportMapper mapper;
	private final MesBatchReworkInputMapper capabilities;
	private final PermissionService permissions;
	private final MesExecutionTemplateService templates;

	/** 先校验原动作和选择正文，再由调用方取得原生报工请求锁。 */
	Command parse(String raw) {
		require(raw != null && !raw.isBlank() && raw.length() <= 16_384, "请提供本次报工动作和原实物份额");
		Command command = decode(raw, Command.class, "批返工报工正文无效");
		require(command != null && uuid(command.actionId()) && uuid(command.expectedStartActionId()),
				"报工或原开工动作号无效");
		return new Command(command.actionId(), command.expectedStartActionId(),
				normalizeParts(command.parts(), INVALID_PARTS));
	}

	/** 当前余额及最近回执，或按原号恢复同厂确已提交的报工明细。 */
	View read(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String actionId) {
		require(actionId == null || uuid(actionId), "批返工报工原动作号无效");
		if (!MesBatchReworkPlanAuthority.owns(order)) {
			return null;
		}
		requireAvailable(READ);
		String raw = mapper.read(order.getTenantId(), order.getFactoryCode(), arrange.getId(), actionId);
		if (raw == null) {
			return null;
		}
		View view = verified(order, operation, arrange, raw);
		if (actionId == null) {
			require(view.state() == State.READY || view.state() == State.DEPLETED, INVALID);
		} else {
			require(view.state() == State.REPORTED && actionId.equals(view.actionId()), INVALID);
		}
		return outcome(view, operation, arrange);
	}

	/** 在原派工执行锁内核定当前实物及有效产出份额。 */
	View begin(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, Command command,
			MesReportChannelEnum channel) {
		require(MesBatchReworkPlanAuthority.owns(order), "当前派工没有可报工的原批返工来源");
		require(assigned(arrange), "当前实名不是原派工指定执行员工");
		require(manual(operation, arrange), "当前派工冻结为设备自动报工，原实物凭证入口只接受人工报工");
		require(channelAllowed(templates.contract(arrange), channel),
				"原派工冻结策略未开放当前工位或移动报工入口");
		require(text(arrange.getActualWorksiteCode(), 100), "当前派工没有真实开工工位");
		var user = SecurityUtils.getUser();
		requireAvailable(BEGIN);
		BigDecimal total = sumParts(command.parts(), INVALID_PARTS);
		View view = verified(order, operation, arrange, mapper.begin(order.getTenantId(), order.getFactoryCode(),
				arrange.getId(), command.actionId(), user.getId(), user.getUsername(), arrange.getActualWorksiteCode(),
				command.expectedStartActionId(), total, encode(command.parts())));
		require((view.state() == State.PREPARED || view.state() == State.REPORTED)
				&& command.actionId().equals(view.actionId()) && command.expectedStartActionId().equals(view.startActionId())
				&& user.getId().toString().equals(view.actorId())
				&& viewQuantity(view).compareTo(total) == 0
				&& command.parts().equals(normalizeParts(view.parts(), INVALID)), INVALID);
		return view;
	}

	/** 报工、正式入库、原库存扣减及回执必须为同次真实提交。 */
	View finish(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, View prepared,
			Long reportId) {
		requireAvailable(FINISH);
		View view = verified(order, operation, arrange, mapper.finish(order.getTenantId(), order.getFactoryCode(),
				arrange.getId(), prepared.actionId(), Long.parseLong(prepared.actorId())));
		require(view.state() == State.REPORTED && prepared.actionId().equals(view.actionId())
				&& prepared.actorId().equals(view.actorId()) && prepared.startActionId().equals(view.startActionId())
				&& viewQuantity(prepared).compareTo(viewQuantity(view)) == 0
				&& normalizeParts(prepared.parts(), INVALID).equals(normalizeParts(view.parts(), INVALID))
				&& reportId != null && reportId.toString().equals(view.reportId()), INVALID);
		return outcome(view, operation, arrange);
	}

	/** 查询和提交回执使用同一冻结渠道及操作人资格。 */
	View outcome(View view, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange) {
		MesExecutionContractDTO contract = templates.contract(arrange);
		boolean manual = manual(operation, arrange);
		boolean station = manual && channelAllowed(contract, MesReportChannelEnum.STATION);
		boolean mobile = manual && channelAllowed(contract, MesReportChannelEnum.MOBILE);
		boolean allowed = view.state() == State.READY && assigned(arrange) && (station || mobile)
				&& permissions.hasPermission("mesTaskReport:report", "mesStationPass:report");
		return view.withAccess(allowed, station, mobile);
	}

	/** 同事务证明不能被通用报工、重工组合入口或另一派工借用。 */
	void requirePrepared(View proof, MesTaskEntity order, MesTaskArrangeEntity arrange,
			MesReportChannelEnum channel, String requestId, BigDecimal amount) {
		if (!MesBatchReworkPlanAuthority.owns(order)) {
			require(proof == null, INVALID);
			return;
		}
		require(proof != null && proof.state() == State.PREPARED
						&& (channel == MesReportChannelEnum.STATION || channel == MesReportChannelEnum.MOBILE)
						&& order.getId().toString().equals(proof.workOrderId())
						&& arrange.getId().toString().equals(proof.arrangeId())
						&& proof.actionId().equals(requestId) && amount != null
						&& amount.compareTo(viewQuantity(proof)) == 0,
				"批返工须从实际开工的专用报工入口选择原判退凭证");
	}

	private View verified(MesTaskEntity order, MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, String raw) {
		require(raw != null, INVALID);
		View view = decode(raw, View.class, INVALID);
		require(view != null && view.state() != null && !view.canReport() && !view.stationAllowed() && !view.mobileAllowed()
				&& order.getTenantId().toString().equals(view.tenantId()) && order.getFactoryCode().equals(view.factoryCode())
				&& order.getId().toString().equals(view.workOrderId()) && order.getCode().equals(view.workOrderCode())
				&& arrange.getId().toString().equals(view.arrangeId()) && arrange.getCode().equals(view.arrangeCode())
				&& operation.getId().toString().equals(view.operationId()) && operation.getCode().equals(view.operationCode())
				&& uuid(view.startActionId()) && text(view.unit(), 100)
				&& text(view.workerCode(), 100) && view.workerCode().equals(arrange.getWorkerCode())
				&& text(view.worksiteCode(), 100) && view.worksiteCode().equals(arrange.getActualWorksiteCode())
				&& view.worksiteCode().equals(arrange.getWorksiteCodes())
				&& ReportModeEnum.QUANTITY.getCode().equals(view.reportMode())
				&& view.reportMode().equals(arrange.getReportMode()), INVALID);
		if (view.state() == State.READY || view.state() == State.DEPLETED) {
			verifyCurrent(view);
		} else {
			require(uuid(view.actionId()) && id(view.actorId()) && view.sourceShares() == null
					&& view.recentReports() == null, INVALID);
			BigDecimal amount = viewQuantity(view);
			BigDecimal remaining = nonnegative(view.remainingQuantity());
			require(sumParts(normalizeParts(view.parts(), INVALID), INVALID).compareTo(amount) == 0, INVALID);
			if (view.state() == State.REPORTED) {
				require(amount.add(remaining).compareTo(MAX_QUANTITY) <= 0, INVALID);
				verifyReported(view);
			} else {
				require(noResult(view) && remaining.compareTo(amount) >= 0, INVALID);
			}
		}
		return view;
	}

	private void verifyCurrent(View view) {
		require(view.actionId() == null && view.actorId() == null && view.quantity() == null
				&& view.parts() == null && noResult(view) && view.sourceShares() != null
				&& !view.sourceShares().isEmpty() && view.recentReports() != null
				&& view.recentReports().size() <= 20, INVALID);
		var ordinals = new HashSet<String>();
		BigDecimal remainingSum = BigDecimal.ZERO;
		for (var source : view.sourceShares()) {
			require(source != null && id(source.sourceOrdinal()) && ordinals.add(source.sourceOrdinal())
					&& id(source.stockId()) && id(source.originalStockId()) && id(source.reportId())
					&& validSourcePlan(source.issueId(), source.issueNo()) && view.unit().equals(source.unit())
					&& text(source.verificationMode(), 32) && text(source.verificationCode(), 500)
					&& text(source.originalReportMode(), 32), INVALID);
			BigDecimal remaining = nonnegative(source.remainingQuantity());
			require(remaining.compareTo(quantity(source.approvedQuantity(), INVALID)) <= 0, INVALID);
			remainingSum = remainingSum.add(remaining);
		}
		require(remainingSum.compareTo(nonnegative(view.remainingQuantity())) == 0
				&& ((view.state() == State.READY && remainingSum.signum() > 0)
						|| (view.state() == State.DEPLETED && remainingSum.signum() == 0)), INVALID);
		var actions = new HashSet<String>();
		for (var report : view.recentReports()) {
			require(report != null && uuid(report.actionId()) && actions.add(report.actionId()) && id(report.reportId()), INVALID);
			quantity(report.quantity(), INVALID);
			verifyTime(report.reportedAt());
		}
	}

	private boolean validSourcePlan(String issueId, String issueNo) {
		if (issueId == null) {
			return issueNo == null;
		}
		return id(issueId) && text(issueNo, 100);
	}

	private void verifyReported(View view) {
		require(id(view.reportId()) && id(view.outputStockId()) && id(view.outputFlowId()) && view.stockDebits() != null,
				INVALID);
		verifyTime(view.reportedAt());
		Map<String, BigDecimal> expected = new HashMap<>();
		for (Part part : view.parts()) {
			expected.merge(part.stockId(), quantity(part.quantity(), INVALID), BigDecimal::add);
		}
		Map<String, BigDecimal> actual = new HashMap<>();
		var flowIds = new HashSet<String>();
		for (var debit : view.stockDebits()) {
			require(debit != null && id(debit.stockId()) && id(debit.originalStockId()) && id(debit.reportId())
					&& id(debit.flowId()) && flowIds.add(debit.flowId()), INVALID);
			BigDecimal amount = quantity(debit.quantity(), INVALID);
			require(nonnegative(debit.beforeQuantity()).subtract(nonnegative(debit.afterQuantity())).compareTo(amount) == 0,
					INVALID);
			actual.merge(debit.stockId(), amount, BigDecimal::add);
		}
		require(expected.keySet().equals(actual.keySet())
				&& expected.entrySet().stream().allMatch(entry -> entry.getValue().compareTo(actual.get(entry.getKey())) == 0),
				INVALID);
	}

	private boolean noResult(View view) {
		return view.reportId() == null && view.outputStockId() == null && view.outputFlowId() == null
				&& view.reportedAt() == null && view.stockDebits() == null;
	}

	private List<Part> normalizeParts(List<Part> parts, String message) {
		require(parts != null && !parts.isEmpty() && parts.size() <= MAX_PARTS, message);
		var normalized = new ArrayList<Part>();
		var ordinals = new HashSet<String>();
		for (Part part : parts) {
			require(part != null && id(part.sourceOrdinal()) && ordinals.add(part.sourceOrdinal())
					&& id(part.stockId()), message);
			BigDecimal count = quantity(part.quantity(), message);
			normalized.add(new Part(part.sourceOrdinal(), part.stockId(), count.stripTrailingZeros().toPlainString()));
		}
		normalized.sort(Comparator.comparingLong(part -> Long.parseLong(part.sourceOrdinal())));
		return List.copyOf(normalized);
	}

	private BigDecimal sumParts(List<Part> parts, String message) {
		BigDecimal total = parts.stream().map(part -> quantity(part.quantity(), message))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		require(total.compareTo(MAX_QUANTITY) <= 0, "批返工报工总数量超过5000");
		return total;
	}

	private BigDecimal nonnegative(String value) {
		if (value != null && value.matches("0(?:\\.0+)?")) {
			return BigDecimal.ZERO;
		}
		return quantity(value, INVALID);
	}

	private BigDecimal viewQuantity(View view) {
		return quantity(view.quantity(), INVALID);
	}

	private void verifyTime(String value) {
		require(text(value, 50), INVALID);
		try {
			LocalDateTime.parse(value);
		} catch (DateTimeParseException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
	}

	private boolean assigned(MesTaskArrangeEntity arrange) {
		var user = SecurityUtils.getUser();
		return user != null && user.getId() != null && user.getId() > 0
				&& text(user.getUsername(), 100) && user.getUsername().equals(arrange.getWorkerCode());
	}

	private boolean manual(MesProduceTaskEntity operation, MesTaskArrangeEntity arrange) {
		return MesWorksiteTriggerProjection.forExecution(operation, arrange) != WorksiteTypeEnum.AUTO;
	}

	private boolean channelAllowed(MesExecutionContractDTO contract, MesReportChannelEnum channel) {
		return contract.getAllowedTriggers().contains(channel.getTriggerCode())
				&& (channel == MesReportChannelEnum.MOBILE && Boolean.TRUE.equals(contract.getMobileAllowed())
						|| channel == MesReportChannelEnum.STATION && Boolean.TRUE.equals(contract.getStationAllowed()));
	}

	private void requireAvailable(String signature) {
		require(Boolean.TRUE.equals(capabilities.available(signature)), "批返工报工未就绪，请核对数据库第576节");
	}

	private <T> T decode(String raw, Class<T> type, String message) {
		try {
			return JSON.readValue(raw, type);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(message, invalid);
		}
	}

	private String encode(List<Part> parts) {
		try {
			return JSON.writeValueAsString(parts);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(INVALID_PARTS, invalid);
		}
	}
}
