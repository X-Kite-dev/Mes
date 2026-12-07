package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.VerificationMode;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Check;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Line;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Operation;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.View;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** 沿真实判退原件登记工单级现场交接，保留独立的库存隔离和原证据。 */
@Service
@RequiredArgsConstructor
public class MesBatchReworkInputService {

	private static final String READ = "mom_mes.batch_rework_input_570(bigint,text,bigint)";
	private static final String RECEIPT = "mom_mes.batch_rework_input_receipt_570(bigint,text,bigint,uuid)";
	private static final String MOVE = "mom_mes.move_batch_rework_input_570(bigint,text,bigint,uuid,bigint,bigint,text,jsonb)";
	private static final String PREFIX = "QMS-RW-BATCH-";
	private static final String INVALID = "批返工实物交接原件、版本或数量待核";
	private static final String INVALID_CHECKS = "须逐笔提交实际判退库存、实点数量及现场凭证";
	private static final String NIL_UUID = "00000000-0000-0000-0000-000000000000";
	private static final int MAX_DOCUMENT = 65_536;
	private static final int MAX_LINES = 50;
	private static final int MAX_VERSION = Integer.MAX_VALUE;
	private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(5000);
	private static final Pattern DECIMAL = Pattern.compile("[0-9]{1,4}(?:\\.[0-9]{1,12})?");
	private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,18}");
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final MesActualFactoryAccessService access;
	private final MesBatchReworkInputMapper mapper;

	/**
	 * 以当前实际组织和工单主键核对真实判退库存，读最新或指定原动作的现场交接。
	 * @param workOrderId 当前有权工厂的 MES 工单主键
	 * @param actionId 查询某次首次回执时提供的动作 UUID，空值读取最新状态
	 * @return 当前工单实物回执，普通工单或无相符的批返工原件时为空
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(long workOrderId, String actionId) {
		Scope scope = scope(workOrderId, "read");
		require(actionId == null || uuid(actionId), "请提供首次实物交接的有效动作号");
		String raw = actionId == null
				? call(READ, null, () -> mapper.read(scope.tenant(), scope.factory(), scope.workOrderId()))
				: call(RECEIPT, null, () -> mapper.receipt(scope.tenant(), scope.factory(), scope.workOrderId(), actionId));
		if (raw == null) {
			return null;
		}
		View result = verified(raw, scope);
		require(actionId == null || actionId.equals(result.actionId()), INVALID);
		return result;
	}

	/**
	 * 按原动作及期望版本核对整批实物。登记及回执验证在同一事务内处理，禁止部分接收。
	 * @param workOrderId 当前授权工厂的返工工单主键
	 * @param raw 首次动作号、观察版本和逐笔实际点交凭证组成的 JSON
	 * @return 原动作首次接收或退回的正式回执，后续动作不改写该回执
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View move(long workOrderId, String raw) {
		Scope scope = scope(workOrderId, "write");
		require(raw != null && !raw.isBlank() && raw.length() <= MAX_DOCUMENT, INVALID_CHECKS);
		Command command = decode(raw, Command.class, INVALID_CHECKS);
		require(command != null && command.operation() != null && uuid(command.actionId()), INVALID_CHECKS);
		long version = number(command.expectedVersion(), INVALID_CHECKS);
		require(version < MAX_VERSION, INVALID_CHECKS);
		List<Check> checks = normalizeChecks(command.checks());
		String body = encode(checks);

		// 不预读并拒绝旧版本，数据库须先判断本次原动作是否已提交，以便断线恢复。
		String saved = call(MOVE, command.actionId(), () -> mapper.move(scope.tenant(), scope.factory(),
				scope.workOrderId(), command.actionId(), scope.actor(), version, command.operation().name(), body));
		View result = verified(saved, scope);
		State expected = command.operation() == Operation.RECEIVE ? State.RECEIVED : State.RETURNED;
		require(expected == result.state() && Long.toString(version + 1).equals(result.version())
						&& command.actionId().equals(result.actionId()) && Long.toString(scope.actor()).equals(result.actionBy()),
				INVALID);
		require(new HashSet<>(checks).equals(new HashSet<>(normalizeChecks(result.checks()))), INVALID);
		return result;
	}

	private View verified(String raw, Scope scope) {
		require(raw != null, INVALID);
		View view = decode(raw, View.class, INVALID);
		require(view != null && Long.toString(scope.tenant()).equals(view.tenantId())
						&& scope.factory().equals(view.factoryCode()) && Long.toString(scope.workOrderId()).equals(view.workOrderId())
						&& text(view.workOrderCode(), 100) && id(view.taskId()) && uuid(view.basisId())
						&& (PREFIX + view.basisId()).equals(view.requestId()) && view.state() != null && text(view.unit(), 100),
				INVALID);
		long version = number(view.version(), INVALID);
		if (view.state() == State.READY) {
			require(version == 0 && view.actionId() == null && view.actionBy() == null && view.actionAt() == null
					&& view.checks() == null, INVALID);
		} else {
			require(version > 0 && version <= MAX_VERSION && uuid(view.actionId()) && id(view.actionBy()), INVALID);
			verifyTime(view.actionAt());
		}

		require(view.lines() != null && !view.lines().isEmpty() && view.lines().size() <= MAX_LINES, INVALID);
		BigDecimal total = BigDecimal.ZERO;
		var ids = new HashSet<String>();
		for (Line line : view.lines()) {
			require(line != null && id(line.stockId()) && ids.add(line.stockId()) && id(line.originalStockId())
							&& id(line.reportId()) && view.unit().equals(line.unit())
							&& optionalText(line.warehouseCode(), 100) && optionalText(line.siteCode(), 100)
							&& optionalText(line.physicalLocationCode(), 100) && line.verificationMode() != null,
					INVALID);
			require(line.verificationMode() == VerificationMode.LABEL
					? text(line.verificationCode(), 200) : line.verificationCode() == null, INVALID);
			total = total.add(quantity(line.quantity(), INVALID));
		}
		require(total.compareTo(quantity(view.quantity(), INVALID)) == 0, INVALID);
		if (view.state() != State.READY) {
			verifyChecks(normalizeChecks(view.checks()), inventory(view.lines()));
		}
		return view;
	}

	/** 实点行必须覆盖全部获批原件。标签模式保存原扫描值，批次凭证模式保存实际现场证据。 */
	static void verifyChecks(List<Check> checks, Map<String, Line> stock) {
		require(checks.size() == stock.size(), INVALID);
		for (Check check : checks) {
			Line line = stock.remove(check.stockId());
			require(line != null && quantity(line.quantity(), INVALID).compareTo(quantity(check.quantity(), INVALID)) == 0
							&& (line.verificationMode() != VerificationMode.LABEL || check.evidence().equals(line.verificationCode())),
					INVALID);
		}
	}

	static Map<String, Line> inventory(List<Line> lines) {
		Map<String, Line> result = new HashMap<>();
		for (Line line : lines) {
			result.put(line.stockId(), line);
		}
		return result;
	}

	/** 工单交接与工位签收共用同一逐笔现场凭证和精确数量校验。 */
	static List<Check> normalizeChecks(List<Check> checks) {
		require(checks != null && !checks.isEmpty() && checks.size() <= MAX_LINES, INVALID_CHECKS);
		var normalized = new ArrayList<Check>(checks.size());
		var ids = new HashSet<String>();
		for (Check check : checks) {
			require(check != null && id(check.stockId()) && ids.add(check.stockId()) && check.evidence() != null,
					INVALID_CHECKS);
			String evidence = check.evidence().strip();
			require(text(evidence, 500), INVALID_CHECKS);
			String quantity = quantity(check.quantity(), INVALID_CHECKS).stripTrailingZeros().toPlainString();
			normalized.add(new Check(check.stockId(), quantity, evidence));
		}
		return normalized;
	}

	/** 写失败按实际回执核对原动作，业务条件不符可直接展示数据库给出的业务原因。 */
	private String call(String signature, String action, Supplier<String> query) {
		try {
			Boolean available = mapper.available(signature);
			require(available != null, "批返工工单交接尚未开通，请核对数据库第570节");
			require(available, "当前服务缺少批返工工单交接的数据库执行权限");
			return query.get();
		} catch (DataAccessException failure) {
			if (failure.getMostSpecificCause() instanceof PSQLException sql && "P0001".equals(sql.getSQLState())) {
				var detail = sql.getServerErrorMessage();
				String message = detail == null ? null : detail.getMessage();
				if (text(message, 500)) {
					// 客户端只在正式拒绝带同一动作号时结束原请求，网络未知仍保留原号。
					String rejection = action == null ? message : "交接未受理。" + message + "。动作号 " + action;
					throw new CheckedException(rejection, failure);
				}
			}
			throw new CheckedException(action == null ? "暂时无法查询批返工实物交接，请稍后重试"
					: "本次实物交接结果待核，请按原动作号查询或续办：" + action, failure);
		}
	}

	private Scope scope(long workOrderId, String permission) {
		require(workOrderId > 0, "批返工工单编号无效");
		String factory = access.require(permission);
		return new Scope(TenantContextHolder.getTenantId(), factory, workOrderId, SecurityUtils.getUser().getId());
	}

	private <T> T decode(String raw, Class<T> type, String message) {
		try {
			return JSON.readValue(raw, type);
		} catch (JsonProcessingException bad) {
			throw new CheckedException(message, bad);
		}
	}

	private String encode(List<Check> checks) {
		try {
			return JSON.writeValueAsString(checks);
		} catch (JsonProcessingException bad) {
			throw new CheckedException(INVALID_CHECKS, bad);
		}
	}

	static BigDecimal quantity(String value, String message) {
		require(value != null && DECIMAL.matcher(value).matches(), message);
		BigDecimal amount = new BigDecimal(value);
		require(amount.signum() > 0 && amount.compareTo(MAX_QUANTITY) <= 0 && amount.stripTrailingZeros().scale() <= 0,
				message);
		return amount;
	}

	private long number(String value, String message) {
		require(value != null && NUMBER.matcher(value).matches(), message);
		try {
			return Long.parseLong(value);
		} catch (NumberFormatException bad) {
			throw new CheckedException(message, bad);
		}
	}

	static boolean id(String value) {
		return value != null && !value.startsWith("0") && NUMBER.matcher(value).matches()
				&& (value.length() < 19 || value.compareTo(Long.toString(Long.MAX_VALUE)) <= 0);
	}

	static boolean uuid(String value) {
		if (value == null || value.length() != 36 || NIL_UUID.equals(value)) {
			return false;
		}
		try {
			return UUID.fromString(value).toString().equals(value);
		} catch (IllegalArgumentException bad) {
			return false;
		}
	}

	private boolean optionalText(String value, int size) {
		return value == null || text(value, size);
	}

	static boolean text(String value, int size) {
		return value != null && !value.isBlank() && value.equals(value.strip())
				&& value.codePointCount(0, value.length()) <= size && value.codePoints().noneMatch(Character::isISOControl);
	}

	private void verifyTime(String value) {
		require(text(value, 50), INVALID);
		try {
			OffsetDateTime.parse(value);
		} catch (DateTimeParseException bad) {
			throw new CheckedException(INVALID, bad);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** 服务鉴权后的实际组织、工单及经办人。 */
	private record Scope(long tenant, String factory, long workOrderId, long actor) {
	}
}
