package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.dto.MdmSplitToolingUsageDTO;
import com.kitex.mom.mdm.dto.MdmToolingCandidateDTO;
import com.kitex.mom.mdm.feign.RemoteMdmToolingService;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import com.kitex.mom.mes.mapper.MesDispatchAllocationMapper;
import com.kitex.mom.mes.mapper.MesToolingExecutionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 在原工单锁内核对拆派实物领还与工序级固定扣减，保留各班自己的领用和实际承担量。 */
@Component
@RequiredArgsConstructor
public class MesSplitToolingSettlement {

	private final MesDispatchAllocationMapper allocation;
	private final MesToolingExecutionMapper executions;
	private final RemoteMdmToolingService mdm;
	private final MesTerminalExecutionGuard terminalGuard;

	/** 有固定实物的拆派用工序原号结算。返回 false 时沿既有单派工完工协议办理。 */
	public boolean settle(MesProduceTaskEntity operation, MesTaskArrangeEntity row, Map<String, BigDecimal> share) {
		if (!MesDispatchToolingBudget.hasShare(row)) {
			return false;
		}
		var fixed = MesDispatchToolingBudget.fixedUsage(operation);
		if (fixed.isEmpty()) {
			return false;
		}
		var peers = peers(row);
		apply(operation, row, share, fixed, peers, false);
		return true;
	}

	/** 首个完工班次须能支付整笔固定用量；余寿不足时只在 MDM 已记账的情况下免去重复预留。 */
	public Map<String, BigDecimal> checkInUsage(MesProduceTaskEntity operation, MesTaskArrangeEntity row,
			Map<String, BigDecimal> share, List<MdmToolingCandidateDTO> candidates) {
		if (!MesDispatchToolingBudget.hasShare(row)) {
			return share;
		}
		var fixed = MesDispatchToolingBudget.fixedUsage(operation);
		var required = new HashMap<>(share);
		required.putAll(fixed);
		boolean shortFixed = candidates.stream().anyMatch(item -> fixed.containsKey(item.getToolingCode())
				&& item.getRemainingLife() != null && item.getRemainingLife().compareTo(fixed.get(item.getToolingCode())) < 0);
		if (shortFixed) {
			var command = command(operation, row, fixed, Map.of(), peers(row), false);
			var paid = mdm.splitFixedPaid(command);
			require(paid != null && paid.isOk() && paid.getData() != null, "无法核实固定用量原扣减，请重试工装领用");
			if (paid.getData()) {
				fixed.keySet().forEach(code -> required.put(code, BigDecimal.ZERO));
			}
		}
		return required;
	}

	/** 旧版零份额的使用班次已完工时，退派或原关闭号重查均可沿其领还记录补核固定用量。 */
	public void reconcileClosed(MesTaskArrangeEntity closed) {
		if (!MesDispatchToolingBudget.hasShare(closed)) {
			return;
		}
		reconcileHistory(closed, false);
	}

	/** 原作业员可在已完工派工补核本班的旧归还记录，重复办理复用同一道工序的实扣。 */
	public void reconcileFinished(MesTaskArrangeEntity source) {
		require("FINISH".equals(source.getStatus()) && source.getStartTime() != null
				&& MesDispatchToolingBudget.hasShare(source), "请选择已实际完工的拆派任务");
		reconcileHistory(source, true);
	}

	private void reconcileHistory(MesTaskArrangeEntity source, boolean selectedOnly) {
		var peers = peers(source);
		var finished = peers.stream().filter(row -> "FINISH".equals(row.getStatus())
				&& MesDispatchToolingBudget.hasShare(row)
				&& (!selectedOnly || Objects.equals(row.getId(), source.getId())))
				.sorted(Comparator.comparing(MesTaskArrangeEntity::getFinishTime, Comparator.nullsLast(Comparator.naturalOrder()))
						.thenComparing(MesTaskArrangeEntity::getId)).toList();
		if (finished.isEmpty()) {
			require(!selectedOnly, "未找到原派工完工记录");
			return;
		}
		var parents = allocation.operations(source.getTenantId(), source.getFactoryCode(), source.getTaskCode())
				.stream().filter(row -> Objects.equals(row.getCode(), source.getProduceTaskCode())).toList();
		require(parents.size() == 1, "固定工装补核缺少唯一原工序");
		var operation = parents.get(0);
		var fixed = MesDispatchToolingBudget.fixedUsage(operation);
		if (fixed.isEmpty()) {
			require(!selectedOnly, "原工序没有固定用量工装");
			return;
		}
		var byDispatch = executions.selectList(new LambdaQueryWrapper<MesToolingExecutionEntity>()
				.eq(MesToolingExecutionEntity::getTenantId, source.getTenantId())
				.eq(MesToolingExecutionEntity::getFactoryCode, source.getFactoryCode())
				.eq(MesToolingExecutionEntity::getTaskCode, source.getTaskCode())
				.eq(MesToolingExecutionEntity::getProduceTaskCode, operation.getCode())
				.eq(versionedHistory(), MesToolingExecutionEntity::getCompletionVersion, 0)
				.in(MesToolingExecutionEntity::getArrangeCode, finished.stream().map(MesTaskArrangeEntity::getCode).toList())
				.in(MesToolingExecutionEntity::getToolingCode, fixed.keySet()))
				.stream().collect(Collectors.groupingBy(MesToolingExecutionEntity::getArrangeCode));
		for (var row : finished) {
			var records = byDispatch.getOrDefault(row.getCode(), List.of());
			require(records.size() == fixed.size(), "已完工派工的固定实物归还记录不完整：" + row.getCode());
			if (records.stream().anyMatch(item -> item.getFixedChargeArrangeCode() == null)) {
				var share = MesDispatchToolingBudget.checkedShare(operation, row);
				require(row.getStartTime() != null && row.getFinishTime() != null
						&& records.stream().allMatch(item -> "RELEASED".equals(item.getStatus())
							&& Objects.equals(item.getProduceTaskCode(), row.getProduceTaskCode())
							&& Objects.equals(item.getTaskCode(), row.getTaskCode()) && item.getCheckInTime() != null
							&& item.getStartTime() != null && item.getReleaseTime() != null
							&& item.getFixedChargeArrangeCode() == null && item.getActualLifeUsage() != null
							&& item.getPlannedLifeUsage() != null && share.containsKey(item.getToolingCode())
							&& Objects.equals(item.getLifeConsumptionRequestId(), item.getActualLifeUsage().signum() > 0
									? "MES_FINISH:" + row.getCode() : null)
							&& item.getActualLifeUsage().compareTo(share.get(item.getToolingCode())) == 0
							&& item.getPlannedLifeUsage().compareTo(item.getActualLifeUsage()) == 0),
						"已完工派工缺少真实工装使用、归还或原扣减证据：" + row.getCode());
				apply(operation, row, share, fixed, peers, true);
			}
		}
	}

	private List<MesTaskArrangeEntity> peers(MesTaskArrangeEntity row) {
		return allocation.toolingPeers(row.getTenantId(), row.getFactoryCode(), row.getTaskCode(), row.getProduceTaskCode());
	}

	private void apply(MesProduceTaskEntity operation, MesTaskArrangeEntity row, Map<String, BigDecimal> share,
			Map<String, BigDecimal> fixed, List<MesTaskArrangeEntity> peers, boolean recover) {
		MesDispatchToolingBudget.verifySource(operation, row);
		Set<String> owners = new HashSet<>();
		peers.stream().filter(peer -> peer.getStartTime() != null).forEach(peer -> owners.add(peer.getCode()));

		require(owners.contains(row.getCode()) && share.keySet().containsAll(fixed.keySet()), "派工缺少固定实物原分配");
		Map<String, BigDecimal> variable = new HashMap<>();
		share.forEach((code, value) -> {
			if (!fixed.containsKey(code) && value.signum() > 0) {
				variable.put(code, value);
			}
		});
		var command = command(operation, row, fixed, variable, peers, recover);
		terminalGuard.beforeProductionRemoteWrite();
		var result = mdm.settleSplit(command);
		require(result != null && result.isOk() && result.getData() != null, "MDM 未确认工序固定扣减，请沿原派工重试");
		var receipt = result.getData();
		require(row.getCode().equals(receipt.arrangeCode()) && owners.contains(receipt.fixedArrangeCode())
				&& (("MES_OP_FIXED:" + operation.getId()).equals(receipt.fixedRequestId())
					|| command.getPriorHolders().contains(receipt.fixedArrangeCode())
						&& ("MES_FINISH:" + receipt.fixedArrangeCode()).equals(receipt.fixedRequestId()))
				&& receipt.fixedUsage() != null && fixed.keySet().equals(receipt.fixedUsage().keySet())
				&& fixed.entrySet().stream().allMatch(e -> receipt.fixedUsage().get(e.getKey()) != null
					&& e.getValue().compareTo(receipt.fixedUsage().get(e.getKey())) == 0),
				"MDM 固定扣减回执与实际工序、派工或冻结用量不符");
		var remaining = new HashMap<>(variable);
		require(receipt.variableReceipts() != null, "MDM 未返回本班变动用量回执");
		for (var item : receipt.variableReceipts()) {
			BigDecimal expected = item == null ? null : remaining.remove(item.getToolingCode());
			require(expected != null && item.getUsage() != null && expected.compareTo(item.getUsage()) == 0,
					"MDM 拆派变动用量回执不符");
		}
		require(remaining.isEmpty(), "MDM 拆派回执缺少实物");
		var now = LocalDateTime.now();
		boolean versioned = versionedHistory();
		for (var entry : share.entrySet()) {
			boolean shared = fixed.containsKey(entry.getKey());
			if (recover && !shared) {
				continue;
			}
			var actual = entry.getValue();
			String debit = actual.signum() == 0 ? null : "MES_FINISH:" + row.getCode();
			if (shared) {
				actual = row.getCode().equals(receipt.fixedArrangeCode()) ? fixed.get(entry.getKey()) : BigDecimal.ZERO;
				debit = receipt.fixedRequestId();
			}
			var update = new LambdaUpdateWrapper<MesToolingExecutionEntity>()
					.eq(MesToolingExecutionEntity::getTenantId, row.getTenantId())
					.eq(MesToolingExecutionEntity::getFactoryCode, row.getFactoryCode())
					.eq(MesToolingExecutionEntity::getTaskCode, row.getTaskCode())
					.eq(MesToolingExecutionEntity::getProduceTaskCode, operation.getCode())
					.eq(MesToolingExecutionEntity::getArrangeCode, row.getCode())
					.eq(versioned, MesToolingExecutionEntity::getCompletionVersion, 0)
					.eq(MesToolingExecutionEntity::getToolingCode, entry.getKey())
					.eq(MesToolingExecutionEntity::getPlannedLifeUsage, entry.getValue())
					.set(MesToolingExecutionEntity::getActualLifeUsage, actual)
					.set(MesToolingExecutionEntity::getLifeConsumptionRequestId, debit)
					.set(MesToolingExecutionEntity::getFixedChargeArrangeCode, shared ? receipt.fixedArrangeCode() : null);
			if (recover) {
				update.eq(MesToolingExecutionEntity::getStatus, "RELEASED")
						.isNull(MesToolingExecutionEntity::getFixedChargeArrangeCode)
						.eq(MesToolingExecutionEntity::getActualLifeUsage, entry.getValue());
			} else {
				update.in(MesToolingExecutionEntity::getStatus, List.of("CHECKED_IN", "IN_USE"))
						.set(MesToolingExecutionEntity::getStatus, "RELEASED")
						.set(MesToolingExecutionEntity::getReleaseTime, now);
			}
			require(executions.update(null, update) == 1, "工装实际领还记录已变化，请按原派工核回扣减");
		}
	}

	private MdmSplitToolingUsageDTO command(MesProduceTaskEntity operation, MesTaskArrangeEntity row,
			Map<String, BigDecimal> fixed, Map<String, BigDecimal> variable, List<MesTaskArrangeEntity> peers,
			boolean recover) {
		Set<String> possibleLegacy = new HashSet<>();
		for (var peer : peers) {
			if (peer.getStartTime() != null && MesDispatchToolingBudget.hasShare(peer)) {
				var saved = MesDispatchToolingBudget.checkedShare(operation, peer);
				if (fixed.keySet().stream().anyMatch(code -> saved.containsKey(code) && saved.get(code).signum() > 0)) {
					possibleLegacy.add(peer.getCode());
				}
			}
		}
		var command = new MdmSplitToolingUsageDTO();
		command.setOperationId(operation.getId());
		command.setArrangeCode(row.getCode());
		command.setFixedUsage(fixed);
		command.setVariableUsage(variable);
		command.setRecordedLegacyPayer(recordedLegacyPayer(row, fixed, possibleLegacy));
		command.setPriorHolders(possibleLegacy.stream().sorted().toList());
		command.setRecoverReleased(recover);
		return command;
	}

	/** 其他班次已有旧正实扣时，即使本次从零份额派工进入，也必须能对上那张旧原单。 */
	private String recordedLegacyPayer(MesTaskArrangeEntity row, Map<String, BigDecimal> fixed,
			Set<String> priorHolders) {
		var recorded = executions.selectList(new LambdaQueryWrapper<MesToolingExecutionEntity>()
				.eq(MesToolingExecutionEntity::getTenantId, row.getTenantId())
				.eq(MesToolingExecutionEntity::getFactoryCode, row.getFactoryCode())
				.eq(MesToolingExecutionEntity::getTaskCode, row.getTaskCode())
				.eq(MesToolingExecutionEntity::getProduceTaskCode, row.getProduceTaskCode())
				.eq(versionedHistory(), MesToolingExecutionEntity::getCompletionVersion, 0)
				.eq(MesToolingExecutionEntity::getStatus, "RELEASED")
				.isNull(MesToolingExecutionEntity::getFixedChargeArrangeCode)
				.gt(MesToolingExecutionEntity::getActualLifeUsage, BigDecimal.ZERO)
				.in(MesToolingExecutionEntity::getToolingCode, fixed.keySet()));
		if (recorded.isEmpty()) {
			return null;
		}
		String owner = recorded.get(0).getArrangeCode();
		var seen = new HashSet<String>();
		require(priorHolders.contains(owner) && recorded.stream().allMatch(item ->
				owner.equals(item.getArrangeCode()) && seen.add(item.getToolingCode())
						&& fixed.get(item.getToolingCode()).compareTo(item.getActualLifeUsage()) == 0
						&& ("MES_FINISH:" + owner).equals(item.getLifeConsumptionRequestId()))
				&& seen.equals(fixed.keySet()), "历史固定用量的实物、派工或原扣减记录不一致");
		return owner;
	}

	/** 老拆派核账始终指向工序的首次物理领还，正轮由独立返工协议结算。 */
	private boolean versionedHistory() {
		int schema = executions.reworkAttemptSchema();
		require(schema >= 0, "工装执行轮次目录或运行授权不完整");
		return schema > 0;
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
