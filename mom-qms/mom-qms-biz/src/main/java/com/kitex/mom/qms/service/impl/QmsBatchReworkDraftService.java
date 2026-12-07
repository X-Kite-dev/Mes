package com.kitex.mom.qms.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.api.feign.RemoteMesTaskService;
import com.kitex.mom.mes.dto.MesBatchReworkDraftDTO;
import com.kitex.mom.qms.dto.QmsBatchReworkDraftDTO.Command;
import com.kitex.mom.qms.dto.QmsBatchReworkDraftDTO.PlanMode;
import com.kitex.mom.qms.dto.QmsBatchReworkDraftDTO.State;
import com.kitex.mom.qms.dto.QmsBatchReworkDraftDTO.View;
import com.kitex.mom.qms.mapper.QmsBatchReworkDraftMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.UUID;
import java.util.function.Supplier;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

/** 实际判退后先持久化质量申请，再沿同一个原号向 MES 申请标准返工草稿。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QmsBatchReworkDraftService {

	private static final String READ = "mom_qms.batch_rework_intake_569(bigint,text,bigint,uuid)";
	private static final String REQUEST = "mom_qms.request_batch_rework_intake_569(bigint,text,bigint,uuid,uuid,bigint)";
	private static final String PREFIX = "QMS-RW-BATCH-";
	private static final String NIL_UUID = new UUID(0L, 0L).toString();
	private static final String INVALID = "批量返工草稿的原号、实际来源或 MES 回执待核";
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(5000);

	private final QmsInspectionHistorySupport access;
	private final QmsBatchReworkDraftMapper mapper;
	private final RemoteMesTaskService mes;
	private final PlatformTransactionManager transactionManager;

	/** 按已判退的实际组织和原任务回查申请，未形成适用原件时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(long taskId, String basisId) {
		return load(scope(taskId, basisId, false), null);
	}

	/**
	 * 首次提交在独立数据库事务中固定原号和实名申请人；仅在该事务提交后用当事人身份请求 MES。
	 * 远端提交但响应丢失时，按原申请从权威库读取回执后再决定是否需要同号续办。
	 */
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public View request(long taskId, String basisId, Command command) {
		var scope = scope(taskId, basisId, true);
		require(command != null, "请按首次提交的动作号办理返工草稿");
		String action = uuid(command.actionId(), "请使用首次提交时的有效动作号");
		require(!NIL_UUID.equals(action), "请使用首次提交时的有效动作号");
		var transaction = new TransactionTemplate(transactionManager);
		transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		View prepared;
		try {
			prepared = transaction.execute(status -> {
				String raw = execute(REQUEST, action, () -> mapper.request(scope.tenant(), scope.factory(), scope.task(),
						scope.basis(), action, scope.actor()));
				return verifyRequest(verify(raw, scope), scope, action);
			});
		} catch (TransactionException failure) {
			throw new CheckedException("暂未确认草稿申请是否提交，请查询原依据及动作号。动作号 " + action, failure);
		}
		require(prepared != null, INVALID);
		if (prepared.state() == State.DRAFT) {
			return prepared;
		}
		R<String> response = null;
		try {
			response = mes.addBatchReworkDraft(new MesBatchReworkDraftDTO.Command(scope.tenant(), scope.factory(),
					prepared.taskId(), prepared.basisId(), prepared.actionId(), prepared.requestId()));
		} catch (RuntimeException failure) {
			// 不保存令牌，也不根据传输异常否定可能已经提交的草稿。
			log.warn("批返工草稿原号待核 requestId={} errorType={}", prepared.requestId(), failure.getClass().getSimpleName());
		}
		View result = verifyRequest(load(scope, action), scope, action);
		if (result.state() == State.PENDING && response != null && !response.isOk()) {
			String message = text(response.getMsg(), 500) ? response.getMsg() : "MES未能办理原返工草稿";
			throw new CheckedException(message + "。请保留首次申请号。动作号 " + action);
		}
		return result;
	}

	private View load(Scope scope, String action) {
		String raw = execute(READ, action, () -> mapper.read(scope.tenant(), scope.factory(), scope.task(), scope.basis()));
		return raw == null ? null : verify(raw, scope);
	}

	private View verifyRequest(View result, Scope scope, String action) {
		require(result != null && (result.state() == State.PENDING || result.state() == State.DRAFT)
				&& action.equals(result.actionId()) && Long.toString(scope.actor()).equals(result.requestedBy()), INVALID);
		return result;
	}

	/** 只接受精确原组织、原号、来源计划数量，以及可核验的首次审批/接单原件。 */
	private View verify(String raw, Scope scope) {
		require(raw != null, INVALID);
		View value = QmsInspectionBasisJson.read(raw, View.class);
		require(value != null && Long.toString(scope.tenant()).equals(value.tenantId())
				&& scope.factory().equals(value.factoryCode())
				&& Long.toString(scope.task()).equals(value.taskId()) && scope.basis().equals(value.basisId())
				&& (PREFIX + scope.basis()).equals(value.requestId()) && value.state() != null
				&& canonicalUuid(value.authorizationId()) && canonicalUuid(value.postingActionId())
				&& text(value.unit(), 100) && text(value.sourceTaskCode(), 200) && text(value.sourceProduceTaskCode(), 200)
				&& text(value.processCode(), 100) && text(value.matCode(), 200) && value.planMode() != null
				&& value.reason() != null && !value.reason().isBlank()
				&& value.reason().codePointCount(0, value.reason().length()) <= 500, INVALID);
		BigDecimal expected = quantity(value.quantity());
		verifyPlan(value, expected);
		if (value.state() == State.READY) {
			require(value.actionId() == null && value.requestedBy() == null && value.requestedAt() == null, INVALID);
		} else {
			require(canonicalUuid(value.actionId()) && id(value.requestedBy()), INVALID);
			time(value.requestedAt());
		}
		if (value.state() == State.DRAFT) {
			require(id(value.mesTaskId()) && text(value.mesTaskCode(), 200)
					&& !time(value.boundAt()).isBefore(time(value.requestedAt())), INVALID);
		} else {
			require(value.mesTaskId() == null && value.mesTaskCode() == null && value.boundAt() == null, INVALID);
		}
		return value;
	}

	private void verifyPlan(View value, BigDecimal expected) {
		require(value.planShares() != null && value.planShares().size() <= 50, INVALID);
		if (value.planMode() == PlanMode.NO_PLAN) {
			require(value.planShares().isEmpty(), INVALID);
			return;
		}
		boolean aps = value.planMode() == PlanMode.APS;
		require(aps || value.planShares().size() == 1, INVALID);
		var issues = new HashSet<String>();
		var allocations = new HashSet<String>();
		BigDecimal sum = BigDecimal.ZERO;
		for (var plan : value.planShares()) {
			require(plan != null && id(plan.issueId()) && issues.add(plan.issueId()) && text(plan.issueNo(), 200)
					&& (aps ? id(plan.allocationId()) && allocations.add(plan.allocationId()) : plan.allocationId() == null),
					INVALID);
			sum = sum.add(quantity(plan.quantity()));
		}
		require(sum.compareTo(expected) == 0, INVALID);
	}

	private String execute(String signature, String action, Supplier<String> call) {
		try {
			Boolean available = mapper.available(signature);
			require(available != null, "批量返工草稿尚未启用，请核对数据库第569节");
			require(available, "当前服务缺少批量返工草稿的数据库执行权限");
			return call.get();
		} catch (DataAccessException failure) {
			if (failure.getMostSpecificCause() instanceof PSQLException error && "P0001".equals(error.getSQLState())) {
				var detail = error.getServerErrorMessage();
				String message = detail == null ? null : detail.getMessage();
				if (!text(message, 500)) {
					message = "原判退凭证、申请人或动作号不匹配，请核对原件";
				}
				throw new CheckedException(action == null ? message : message + "。动作号 " + action, failure);
			}
			throw new CheckedException(action == null ? "暂时无法核对批量返工草稿，请重试"
					: "暂未核对草稿，请从原依据查询同一动作号。动作号 " + action, failure);
		}
	}

	private Scope scope(long task, String basis, boolean write) {
		String factory = write ? access.requireWrite() : access.requireRead();
		require(task > 0, "请选择当前实际工厂的原工序检验任务");
		return new Scope(TenantContextHolder.getTenantId(), factory, task, uuid(basis, "原批量返工依据编号无效"),
				SecurityUtils.getUser().getId());
	}

	private boolean canonicalUuid(String value) {
		return value != null && !NIL_UUID.equals(value) && value.equals(uuid(value, INVALID));
	}

	private String uuid(String value, String message) {
		require(value != null && value.length() == 36, message);
		try {
			String parsed = UUID.fromString(value).toString();
			require(parsed.equalsIgnoreCase(value), message);
			return parsed;
		} catch (IllegalArgumentException failure) {
			throw new CheckedException(message, failure);
		}
	}

	private BigDecimal quantity(String value) {
		require(value != null && value.length() <= 64 && value.matches("[0-9]+(?:\\.[0-9]+)?"), INVALID);
		BigDecimal result = new BigDecimal(value).stripTrailingZeros();
		require(result.signum() > 0 && result.scale() <= 0 && result.compareTo(MAX_QUANTITY) <= 0, INVALID);
		return result;
	}

	private OffsetDateTime time(String value) {
		require(text(value, 40), INVALID);
		try {
			return OffsetDateTime.parse(value);
		} catch (DateTimeParseException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	private boolean text(String value, int limit) {
		return value != null && !value.isBlank() && value.length() <= limit && value.chars().noneMatch(Character::isISOControl);
	}

	private boolean id(String value) {
		return value != null && value.matches("[1-9][0-9]{0,18}")
				&& (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0);
	}

	private record Scope(long tenant, String factory, long task, String basis, long actor) {
	}
}
