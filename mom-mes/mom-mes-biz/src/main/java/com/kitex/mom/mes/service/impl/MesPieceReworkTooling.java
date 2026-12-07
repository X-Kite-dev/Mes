package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.dto.MdmReworkToolingUsageDTO;
import com.kitex.mom.mdm.feign.RemoteMdmToolingService;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import com.kitex.mom.mes.mapper.MesToolingExecutionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 同一派工正轮次的工装领还和实际寿命核账，保留原已结算流水。 */
@Component
@RequiredArgsConstructor
class MesPieceReworkTooling {

	private static final ObjectMapper JSON = new ObjectMapper();

	private final MesToolingExecutionMapper executions;
	private final RemoteMdmToolingService tooling;
	private final MesTerminalExecutionGuard terminal;

	/** 轮次来自实际派工和前轮退回。首轮及旧运行库沿原有合同。 */
	Scope scope(MesTaskArrangeEntity arrange) {
		int versionedSchema = executions.reworkAttemptSchema();
		require(versionedSchema >= 0, "工装执行轮次目录或运行授权不完整");
		if (versionedSchema == 0) {
			return new Scope(false, 0, null);
		}
		String raw = executions.reworkAttempt(arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId());
		require(raw != null, "无法核实原派工的工装执行轮次");
		try {
			var facts = JSON.readTree(raw);
			var version = facts.path("completionVersion");
			require(version.isIntegralNumber() && version.canConvertToInt() && version.intValue() >= 0,
					"原派工的工装执行轮次不明确");
			if (version.intValue() > 0) {
				require(Boolean.TRUE.equals(executions.reworkAttemptReady()), "本轮工装领还及正式寿命结算保护未就绪");
			}
			String report = facts.path("reportId").asText(null);
			require(report == null || report.matches("[1-9][0-9]{0,18}"), "本轮工装回读的报工号无效");
			return new Scope(true, version.intValue(), report);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("原派工的工装执行轮次无法解析", invalid);
		}
	}

	/** 写入与当前现场轮次核对，防止延迟请求将旧轮扫码变成新领用。 */
	void assertExpected(Scope scope, Integer expected) {
		require(Objects.requireNonNullElse(expected, 0) == scope.version(), "工装执行轮次已变化，请刷新派工后重新扫码");
	}

	/** 首轮继续沿原份额。正轮固定用量已由原工序承担，新的工装仍须逐件扫码领还。 */
	Map<String, BigDecimal> expectedUsage(MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, Scope scope) {
		var source = MesDispatchToolingBudget.checkedShare(operation, arrange);
		if (!scope.successor()) {
			return source;
		}
		MesDispatchToolingBudget.verifySource(operation, arrange);
		var expected = new LinkedHashMap<>(source);
		for (String code : MesDispatchToolingBudget.fixedUsage(operation).keySet()) {
			require(expected.containsKey(code), "本轮原工序的固定工装未完整冻结");
			expected.put(code, BigDecimal.ZERO);
		}
		return expected;
	}

	/** MDM 只读核实工序固定用量已有实际正扣，核回原负责派工和真实流水。 */
	void verifyFixedForCheckIn(MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, Scope scope) {
		var fixed = MesDispatchToolingBudget.fixedUsage(operation);
		if (fixed.isEmpty()) {
			return;
		}
		String arrangeId = arrange.getId().toString();
		var response = tooling.readReworkFixed(new MdmReworkToolingUsageDTO.FixedQuery(arrangeId, scope.version()));
		var receipt = response == null ? null : response.getData();
		require(response != null && response.isOk() && receipt != null && arrangeId.equals(receipt.arrangeId())
				&& scope.version() == receipt.completionVersion(), "无法核对原工序固定扣减，请沿原工装记录处理后重试领用");
		Map<String, MdmReworkToolingUsageDTO.Line> lines = lines(receipt.lines(), fixed);
		fixed.forEach((code, value) -> requireFixed(lines.get(code), operation, value));
	}

	/** MDM 由独立已提交的逐件报工及闭合 RUN 决定实耗，原号重试不会改变费用。 */
	void settle(MesProduceTaskEntity operation, MesTaskArrangeEntity arrange, Scope scope,
			Map<String, BigDecimal> expected, LocalDateTime finishedAt) {
		require(scope.reportId() != null, "请先完成本轮原件报工，再完工归还工装");
		String arrangeId = arrange.getId().toString();
		String request = "MES_REWORK_FINISH:" + arrangeId + ":V" + scope.version();
		terminal.beforeProductionRemoteWrite();
		var response = tooling.settleReworkAttempt(new MdmReworkToolingUsageDTO.Command(arrangeId, scope.version(), scope.reportId()));
		var receipt = response == null ? null : response.getData();
		require(response != null && response.isOk() && receipt != null && arrangeId.equals(receipt.arrangeId())
				&& scope.version() == receipt.completionVersion() && request.equals(receipt.requestId())
				&& scope.reportId().equals(receipt.reportId()), "MDM 尚未确认本轮工装扣减，请沿原派工重试"
						+ (response == null || response.getMsg() == null ? "" : "：" + response.getMsg()));
		var fixed = MesDispatchToolingBudget.fixedUsage(operation);
		Map<String, MdmReworkToolingUsageDTO.Line> confirmed = lines(receipt.lines(), expected);
		for (var entry : expected.entrySet()) {
			String code = entry.getKey();
			var line = confirmed.get(code);
			boolean reused = fixed.containsKey(code);
			if (reused) {
				requireFixed(line, operation, fixed.get(code));
			} else if (line.usage().signum() == 0) {
				require(!line.bookedThisAttempt() && line.sourceRequestId() == null
						&& line.sourceArrangeCode() == null && line.ledgerId() == null, "零用量工装回执不能引用扣减流水");
			} else {
				require(line.bookedThisAttempt() && request.equals(line.sourceRequestId())
						&& arrange.getCode().equals(line.sourceArrangeCode()), "变动计量回执不属于本轮原派工");
			}
			int released = executions.update(null, new LambdaUpdateWrapper<MesToolingExecutionEntity>()
					.eq(MesToolingExecutionEntity::getTenantId, arrange.getTenantId())
					.eq(MesToolingExecutionEntity::getFactoryCode, arrange.getFactoryCode())
					.eq(MesToolingExecutionEntity::getTaskCode, arrange.getTaskCode())
					.eq(MesToolingExecutionEntity::getProduceTaskCode, arrange.getProduceTaskCode())
					.eq(MesToolingExecutionEntity::getArrangeCode, arrange.getCode())
					.eq(MesToolingExecutionEntity::getCompletionVersion, scope.version())
					.eq(MesToolingExecutionEntity::getToolingCode, code)
					.eq(MesToolingExecutionEntity::getPlannedLifeUsage, entry.getValue())
					.eq(MesToolingExecutionEntity::getStatus, "IN_USE")
					.set(MesToolingExecutionEntity::getStatus, "RELEASED")
					.set(MesToolingExecutionEntity::getReleaseTime, finishedAt)
					.set(MesToolingExecutionEntity::getActualLifeUsage, reused ? BigDecimal.ZERO : line.usage())
					.set(MesToolingExecutionEntity::getLifeConsumptionRequestId, reused || line.usage().signum() == 0 ? null : request)
					.set(MesToolingExecutionEntity::getReusedFixedLedgerId, reused ? ledgerId(line.ledgerId()) : null)
					.set(MesToolingExecutionEntity::getReusedFixedRequestId, reused ? line.sourceRequestId() : null)
					.set(MesToolingExecutionEntity::getReusedFixedArrangeCode, reused ? line.sourceArrangeCode() : null));
			require(released == 1, "工装[" + code + "]本轮归还未保存，请沿原派工重试核账");
		}
	}

	/** 保证查找以已认证原派工的完整组织、父工序和当前轮次为界。 */
	LambdaQueryWrapper<MesToolingExecutionEntity> current(MesTaskArrangeEntity arrange, Scope scope) {
		return new LambdaQueryWrapper<MesToolingExecutionEntity>()
				.eq(MesToolingExecutionEntity::getTenantId, arrange.getTenantId())
				.eq(MesToolingExecutionEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesToolingExecutionEntity::getTaskCode, arrange.getTaskCode())
				.eq(MesToolingExecutionEntity::getProduceTaskCode, arrange.getProduceTaskCode())
				.eq(MesToolingExecutionEntity::getArrangeCode, arrange.getCode())
				.eq(scope.installed(), MesToolingExecutionEntity::getCompletionVersion, scope.version());
	}

	private Map<String, MdmReworkToolingUsageDTO.Line> lines(List<MdmReworkToolingUsageDTO.Line> rows,
			Map<String, BigDecimal> expected) {
		require(rows != null && rows.size() == expected.size(), "MDM 工装回执未完整返回本次工装集合");
		Map<String, MdmReworkToolingUsageDTO.Line> result = new LinkedHashMap<>();
		for (var row : rows) {
			require(row != null && expected.containsKey(row.toolingCode()) && row.usage() != null && row.usage().signum() >= 0
					&& (row.usage().signum() == 0 || ledgerId(row.ledgerId()) > 0) && result.putIfAbsent(row.toolingCode(), row) == null,
					"MDM 工装回执的原流水、实物或用量不符");
		}
		return result;
	}

	private void requireFixed(MdmReworkToolingUsageDTO.Line line, MesProduceTaskEntity operation, BigDecimal amount) {
		String holder = line.sourceArrangeCode();
		require(!line.bookedThisAttempt() && holder != null && !holder.isBlank() && line.usage().signum() > 0
				&& amount.compareTo(line.usage()) == 0
				&& (("MES_OP_FIXED:" + operation.getId()).equals(line.sourceRequestId())
						|| ("MES_FINISH:" + holder).equals(line.sourceRequestId())), "固定次数原扣减与本工序冻结用量不符");
	}

	private long ledgerId(String value) {
		try {
			return Long.parseLong(value);
		} catch (NumberFormatException invalid) {
			throw new CheckedException("MDM 工装回执缺少合法原流水", invalid);
		}
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** installed 决定是否使用新增列，正版本只用于实际退件后的正式返工派工。 */
	record Scope(boolean installed, int version, String reportId) {
		boolean successor() {
			return version > 0;
		}
	}
}
