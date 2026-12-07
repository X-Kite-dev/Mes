package com.kitex.mom.qms.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.Action;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.Change;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.Policy;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.State;
import com.kitex.mom.qms.dto.QmsBatchReworkInstructionDTO.View;
import com.kitex.mom.qms.mapper.QmsBatchReworkInstructionMapper;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

/** 质量按工序显式启用批量直批，签发及撤签沿首次原号办理。 */
@Service
@RequiredArgsConstructor
public class QmsBatchReworkInstructionService {

	static final String NATIVE_CASE = "mom_qms.is_batch_rework_case_568(bigint,text,bigint,numeric)";
	private static final String LIST = "mom_qms.batch_rework_policies_568(bigint,text)";
	private static final String SAVE = "mom_qms.save_batch_rework_policy_568(bigint,text,text,bigint,boolean,bigint)";
	private static final String READ = "mom_qms.batch_rework_instruction_568(bigint,text,bigint,uuid)";
	private static final String SIGN = "mom_qms.sign_batch_rework_instruction_568(bigint,text,bigint,uuid,uuid,bigint,text)";
	private static final String REVOKE = "mom_qms.revoke_batch_rework_instruction_568(bigint,text,bigint,uuid,uuid,bigint,text)";
	private static final String INVALID = "批量返工配置、签发或实际过账回执待核";
	private static final String NIL_UUID = new UUID(0L, 0L).toString();
	private static final int MAX_NOTE = 500;
	private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");

	private final QmsInspectionHistorySupport access;
	private final QmsBatchReworkInstructionMapper mapper;

	/** 返回实际工厂现行批量直批策略。未配置工序由签发账按待会签处理。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public List<Policy> policies() {
		var scope = scope(false);
		String raw = execute(LIST, null, () -> mapper.policies(scope.tenant(), scope.factory()));
		require(raw != null, INVALID);
		var result = QmsInspectionBasisJson.read(raw, Policy[].class);
		require(result != null, INVALID);
		var processes = new HashSet<String>();
		for (Policy policy : result) {
			verifyPolicy(policy);
			require(processes.add(policy.processCode()), INVALID);
		}
		return List.of(result);
	}

	/** 按实际工厂、原配置版本及实名维护人保存工序设置。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Policy save(Change command) {
		var scope = scope(true);
		require(command != null && command.processCode() != null && command.qualityDirect() != null, "请选择工序和审批方式");
		String process = command.processCode().strip();
		require(text(process, 100), "请选择实际工厂有效工序");
		long expected = positiveLong(command.expectedRevision(), true, "请重新读取原工序批量返工配置版本");
		String raw = execute(SAVE, null, () -> mapper.save(scope.tenant(), scope.factory(), process,
				expected, command.qualityDirect(), scope.actor()));
		require(raw != null, INVALID);
		var result = QmsInspectionBasisJson.read(raw, Policy.class);
		verifyPolicy(result);
		require(process.equals(result.processCode()) && command.qualityDirect().equals(result.qualityDirect()), INVALID);
		return result;
	}

	/** 同组织同任务缺少该原号时返回空，原件已签发或撤签后仍可回查。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(long task, String basisId) {
		var scope = scope(false);
		String basis = basis(task, basisId);
		String raw = execute(READ, null, () -> mapper.read(scope.tenant(), scope.factory(), task, basis));
		return raw == null ? null : view(raw, task, basis);
	}

	/** 按原组织及实际批量配置和车间原件签发，原号重投保留首次凭证。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View sign(long task, String basisId, Action command) {
		return apply(task, basisId, command, false);
	}

	/** 撤签未过账的原指令，保存当次原因及原签发履历。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View revoke(long task, String basisId, Action command) {
		return apply(task, basisId, command, true);
	}

	private View apply(long task, String basisId, Action command, boolean revoke) {
		var scope = scope(true);
		String basis = basis(task, basisId);
		require(command != null, "请填写本次办理的质量依据");
		String action = uuid(command.actionId(), "请使用首次办理时的有效动作号");
		require(!NIL_UUID.equals(action), "请使用首次办理时的有效动作号");
		String reason = command.reason() == null ? null : command.reason().strip();
		require(note(reason), "请填写1至500字的签发或撤签依据");
		String raw;
		if (revoke) {
			raw = execute(REVOKE, action, () -> mapper.revoke(scope.tenant(), scope.factory(), task, basis,
					action, scope.actor(), reason));
		} else {
			raw = execute(SIGN, action, () -> mapper.sign(scope.tenant(), scope.factory(), task, basis,
					action, scope.actor(), reason));
		}
		var result = view(raw, task, basis);
		String actor = Long.toString(scope.actor());
		if (revoke) {
			require(result.state() == State.REVOKED && action.equals(result.revokeActionId())
					&& actor.equals(result.revokedBy()) && reason.equals(result.revokeReason()), INVALID);
		} else {
			require(action.equals(result.authorizationId()) && actor.equals(result.authorizedBy())
					&& reason.equals(result.authorizationReason()), INVALID);
		}
		return result;
	}

	private void verifyPolicy(Policy row) {
		require(row != null && text(row.processCode(), 100) && row.qualityDirect() != null, INVALID);
		positiveLong(row.revision(), false, INVALID);
		positiveLong(row.changedBy(), false, INVALID);
		time(row.changedAt());
	}

	/** 只返回同任务同原号的真实签发/撤签人员与时间；过账数量不能从配置推导。 */
	private View view(String raw, long task, String basis) {
		require(raw != null, INVALID);
		var value = QmsInspectionBasisJson.read(raw, View.class);
		require(value != null && Long.toString(task).equals(value.taskId()) && basis.equals(value.basisId())
				&& value.state() != null && (value.reason() == null || note(value.reason())), INVALID);
		if (value.caseId() != null) {
			positiveLong(value.caseId(), false, INVALID);
		}
		if (value.policyRevision() != null) {
			positiveLong(value.policyRevision(), false, INVALID);
		}
		boolean revoked = value.state() == State.REVOKED;
		boolean posted = value.state() == State.POSTED;
		boolean signed = value.state() == State.SIGNED || revoked || posted;
		var signedAt = event(signed, value.authorizationId(), value.authorizedBy(), value.authorizedAt());
		var revokedAt = event(revoked, value.revokeActionId(), value.revokedBy(), value.revokedAt());
		var postedAt = event(posted, value.postingActionId(), value.postedBy(), value.postedAt());
		require((signed ? note(value.authorizationReason()) && value.policyRevision() != null && value.caseId() != null
				: value.authorizationReason() == null) && (revoked ? note(value.revokeReason()) && !revokedAt.isBefore(signedAt)
				: value.revokeReason() == null), INVALID);
		if (!posted) {
			require(value.lines() == null || value.lines().isEmpty(), INVALID);
			return value;
		}
		require(!postedAt.isBefore(signedAt) && value.lines() != null && !value.lines().isEmpty()
				&& value.lines().size() <= 50, INVALID);
		var stockIds = new HashSet<String>();
		var proofIds = new HashSet<String>();
		for (var line : value.lines()) {
			require(line != null && stockIds.add(line.stockId()) && proofIds.add(line.proofId()) && text(line.unit(), 100)
					&& line.quantity() != null && line.quantity().length() <= 64 && DECIMAL.matcher(line.quantity()).matches()
					&& new BigDecimal(line.quantity()).signum() > 0, INVALID);
			positiveLong(line.stockId(), false, INVALID);
			positiveLong(line.resultStockId(), false, INVALID);
			positiveLong(line.reportId(), false, INVALID);
			positiveLong(line.proofId(), false, INVALID);
		}
		return value;
	}

	private OffsetDateTime event(boolean present, String action, String actor, String at) {
		if (!present) {
			require(action == null && actor == null && at == null, INVALID);
			return null;
		}
		require(!NIL_UUID.equals(action) && uuid(action, INVALID).equals(action), INVALID);
		positiveLong(actor, false, INVALID);
		return time(at);
	}

	private String execute(String signature, String action, Supplier<String> call) {
		try {
			Boolean available = mapper.available(signature);
			require(available != null, "批量返工正式签发尚未启用，请核对数据库第568节");
			require(available, "当前服务缺少批量返工正式签发的数据库执行权限");
			return call.get();
		} catch (DataAccessException failure) {
			if (failure.getMostSpecificCause() instanceof PSQLException error && "P0001".equals(error.getSQLState())) {
				var response = error.getServerErrorMessage();
				String reason = response == null ? null : response.getMessage();
				if (!text(reason, MAX_NOTE)) {
					reason = "原配置、授权或办理条件已变化，请核对原件";
				}
				throw new CheckedException(action == null ? reason : reason + "。动作号 " + action, failure);
			}
			throw new CheckedException(action == null ? "暂时无法核对批量返工配置或签发，请重试"
					: "暂未确认办理结果，请按原申请和动作号查询。动作号 " + action, failure);
		}
	}

	private Scope scope(boolean write) {
		String factory = write ? access.requireWrite() : access.requireRead();
		return new Scope(TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId());
	}

	private String basis(long task, String basis) {
		require(task > 0, "请选择实际工厂原工序检验任务");
		return uuid(basis, "原批量返工依据编号无效");
	}

	private String uuid(String value, String message) {
		require(value != null && value.length() == 36, message);
		try {
			String canonical = UUID.fromString(value).toString();
			require(canonical.equalsIgnoreCase(value), message);
			return canonical;
		} catch (IllegalArgumentException failure) {
			throw new CheckedException(message, failure);
		}
	}

	private long positiveLong(String value, boolean allowZero, String message) {
		require(value != null && value.matches("0|[1-9][0-9]{0,18}"), message);
		try {
			long parsed = Long.parseLong(value);
			require(allowZero || parsed > 0, message);
			return parsed;
		} catch (NumberFormatException failure) {
			throw new CheckedException(message, failure);
		}
	}

	private OffsetDateTime time(String value) {
		require(text(value, 40), INVALID);
		try {
			return OffsetDateTime.parse(value);
		} catch (DateTimeParseException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	private boolean text(String value, int max) {
		return value != null && !value.isBlank() && value.length() <= max && value.chars().noneMatch(Character::isISOControl);
	}

	private boolean note(String value) {
		return value != null && !value.isBlank() && value.equals(value.strip()) && value.indexOf('\0') < 0
				&& value.codePointCount(0, value.length()) <= MAX_NOTE;
	}

	private record Scope(long tenant, String factory, long actor) {
	}
}
