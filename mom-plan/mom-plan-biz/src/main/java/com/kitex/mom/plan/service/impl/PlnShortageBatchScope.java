package com.kitex.mom.plan.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesShortageBatchDTO;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO.BatchChoice;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO.BatchShare;
import com.kitex.mom.plan.entity.PlnIssueEntity;
import com.kitex.mom.plan.entity.PlnSchedulingBatchAllocationEntity;
import com.kitex.mom.plan.entity.PlnSchedulingBatchEntity;
import com.kitex.mom.plan.entity.PlnSchedulingOperationEntity;
import com.kitex.mom.plan.mapper.PlnIssueMapper;
import com.kitex.mom.plan.mapper.PlnSchedulingBatchAllocationMapper;
import com.kitex.mom.plan.mapper.PlnSchedulingBatchMapper;
import com.kitex.mom.plan.mapper.PlnSchedulingOperationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** 缺料重排的执行批范围。按全部分配识别主、次来源，校对工单时沿用原接单身份。 */
@Service
@RequiredArgsConstructor
public class PlnShortageBatchScope {
	private final PlnSchedulingBatchMapper batches;
	private final PlnSchedulingBatchAllocationMapper allocations;
	private final PlnIssueMapper issues;
	private final PlnSchedulingOperationMapper operations;

	/** 批次、原接单合同及共同承担本批的正式生产计划。 */
	record Scope(PlnSchedulingBatchEntity header, MesShortageBatchDTO contract, List<PlnIssueEntity> sources) {
		BatchChoice choice() {
			return new BatchChoice(contract.getTaskId().toString(), contract.getBatchId().toString(), contract.getBatchNo(),
					contract.getBatchType(), contract.getPrimaryIssueNo(), contract.getSourceFingerprint(), contract.getQuantity(),
					contract.getSources().stream().map(row -> new BatchShare(row.getIssueId().toString(),
							row.getIssueNo(), row.getQuantity())).toList());
		}

		PlnIssueEntity primary() {
			return sources.stream().filter(row -> header.getPrimaryIssueId().equals(row.getId())).findFirst().orElseThrow();
		}
	}

	/** 在原计划的锁定任务中寻找关联执行批；普通单批仍沿既有工单入口办理。 */
	List<PlnSchedulingBatchEntity> choices(PlnIssueEntity issue) {
		var ids = batchIds(issue);
		if (ids.isEmpty()) {
			return List.of();
		}
		var rows = batches.selectList(new LambdaQueryWrapper<PlnSchedulingBatchEntity>()
				.eq(PlnSchedulingBatchEntity::getTaskId, issue.getLockTaskId())
				.eq(PlnSchedulingBatchEntity::getTenantId, issue.getTenantId())
				.eq(PlnSchedulingBatchEntity::getFactoryCode, issue.getFactoryCode())
				.in(PlnSchedulingBatchEntity::getId, ids).orderByAsc(PlnSchedulingBatchEntity::getBatchSeq));
		require(rows.size() == ids.size(), "来源分配缺少执行批次头，请核对原正式任务");
		return rows.size() == 1 && "SINGLE".equals(rows.get(0).getBatchType()) ? List.of() : rows;
	}

	/** 对比全部冻结字段，审批期间发生份额变化就重新选批。 */
	Scope frozen(PlnIssueEntity source, BatchChoice choice) {
		Long id = null;
		if (choice != null) {
			try {
				id = Long.valueOf(choice.batchId());
			} catch (NumberFormatException ex) {
				throw new CheckedException("执行批主键无效，请按原单重新选择");
			}
		}
		var scope = resolve(source, id, choice == null ? null : choice.sourceFingerprint(), true);
		require(scope == null || scope.choice().equals(choice), "所选执行批与原来源份额不一致，请重新核对");
		return scope;
	}

	/** 原选择必须仍对应同一份锁定分配。写入时在同一事务内锁住批次与全部来源计划。 */
	Scope resolve(PlnIssueEntity selected, Long batchId, String fingerprint, boolean lock) {
		var choices = choices(selected);
		if (choices.isEmpty() && batchId == null && fingerprint == null) {
			return null;
		}
		require(batchId != null && choices.stream().anyMatch(row -> batchId.equals(row.getId())),
				"请选择原计划分配中的一个执行批次");
		var headerQuery = new LambdaQueryWrapper<PlnSchedulingBatchEntity>().eq(PlnSchedulingBatchEntity::getId, batchId)
				.eq(PlnSchedulingBatchEntity::getTaskId, selected.getLockTaskId())
				.eq(PlnSchedulingBatchEntity::getTenantId, selected.getTenantId())
				.eq(PlnSchedulingBatchEntity::getFactoryCode, selected.getFactoryCode());
		var shareQuery = new LambdaQueryWrapper<PlnSchedulingBatchAllocationEntity>()
				.eq(PlnSchedulingBatchAllocationEntity::getBatchId, batchId)
				.orderByAsc(PlnSchedulingBatchAllocationEntity::getAllocationSeq);
		if (lock) {
			headerQuery.last("FOR UPDATE");
			shareQuery.last("FOR UPDATE");
		}
		var batch = batches.selectOne(headerQuery);
		require(batch != null && Boolean.TRUE.equals(batch.getLockStatus()) && "LOCKED".equals(batch.getBatchStatus())
				&& StrUtil.isNotBlank(fingerprint) && fingerprint.equals(batch.getSourceFingerprint()),
				"原执行批未锁定或分配版本已变化，请重新选批");
		var shares = allocations.selectList(shareQuery);
		require(!shares.isEmpty() && Objects.equals(shares.size(), batch.getAllocationCount())
				&& shares.stream().anyMatch(row -> selected.getId().equals(row.getIssueId())),
				"执行批来源分配不完整");
		var ids = shares.stream().map(PlnSchedulingBatchAllocationEntity::getIssueId).toList();
		var sourceQuery = new LambdaQueryWrapper<PlnIssueEntity>().in(PlnIssueEntity::getId, ids)
				.eq(PlnIssueEntity::getTenantId, selected.getTenantId())
				.eq(PlnIssueEntity::getFactoryCode, selected.getFactoryCode()).orderByAsc(PlnIssueEntity::getId);
		if (lock) {
			sourceQuery.last("FOR UPDATE");
		}
		var sources = issues.selectList(sourceQuery);
		require(sources.size() == shares.size(), "执行批来源计划缺失或重复");
		var byId = sources.stream().collect(Collectors.toMap(PlnIssueEntity::getId, Function.identity()));
		Set<String> numbers = new HashSet<>();
		BigDecimal total = BigDecimal.ZERO;
		for (int index = 0; index < shares.size(); index++) {
			var share = shares.get(index);
			var source = byId.get(share.getIssueId());
			require(source != null && numbers.add(source.getIssueNo()), "批次含有缺失或重复来源计划");
			require(Objects.equals(index + 1, share.getAllocationSeq()) && Objects.equals(share.getTaskId(), batch.getTaskId())
					&& Objects.equals(share.getBatchNo(), batch.getBatchNo()) && Objects.equals(share.getTenantId(), batch.getTenantId())
					&& Objects.equals(share.getFactoryCode(), batch.getFactoryCode()), "来源分配的顺序、任务或组织与正式批次不符");
			require(Objects.equals(share.getIssueNo(), source.getIssueNo()) && Objects.equals(source.getLockTaskId(), batch.getTaskId())
					&& Boolean.TRUE.equals(source.getLockStatus()) && source.getStatus() != null
					&& !Set.of("3", "4").contains(source.getStatus()), "来源计划已结束、解锁或更换正式任务");
			require(Objects.equals(source.getProductCode(), batch.getProductCode())
					&& Objects.equals(source.getEngineeringReleaseId(), batch.getEngineeringReleaseId())
					&& Objects.equals(source.getEngineeringContentHash(), batch.getEngineeringContentHash()),
					"来源计划的产品或工程版本与原批不符");
			require(share.getAllocatedQuantity() != null && share.getAllocatedQuantity().signum() > 0
					&& share.getIssueQuantitySnapshot() != null && source.getNum() != null
					&& source.getNum().compareTo(share.getIssueQuantitySnapshot()) == 0
					&& source.getNum().compareTo(share.getAllocatedQuantity()) >= 0, "来源计划的分配数量与原单不符");
			total = total.add(share.getAllocatedQuantity());
		}
		require(batch.getPlannedQuantity() != null && total.compareTo(batch.getPlannedQuantity()) == 0
				&& Objects.equals(shares.get(0).getIssueId(), batch.getPrimaryIssueId())
				&& Objects.equals(shares.get(0).getIssueNo(), batch.getPrimaryIssueNo()), "执行批总量或主计划与分配不符");
		var contract = new MesShortageBatchDTO().setTaskId(batch.getTaskId()).setBatchId(batchId)
				.setBatchNo(batch.getBatchNo()).setBatchType(batch.getBatchType()).setPrimaryIssueNo(batch.getPrimaryIssueNo())
				.setSourceFingerprint(fingerprint).setQuantity(total.stripTrailingZeros().toPlainString())
				.setSources(shares.stream().map(row -> new MesShortageBatchDTO.Share().setIssueId(row.getIssueId())
						.setIssueNo(row.getIssueNo()).setQuantity(row.getAllocatedQuantity().stripTrailingZeros().toPlainString())).toList());
		return new Scope(batch, contract, sources);
	}

	/** 复核拆批计划交期必须计入其他执行批，合批的次来源同样从分配账定位。 */
	Map<Long, List<PlnSchedulingOperationEntity>> sourceOperations(Scope scope) {
		var header = scope.header();
		var sourceIds = scope.sources().stream().map(PlnIssueEntity::getId).toList();
		var shares = allocations.selectList(new LambdaQueryWrapper<PlnSchedulingBatchAllocationEntity>()
				.eq(PlnSchedulingBatchAllocationEntity::getTaskId, header.getTaskId())
				.eq(PlnSchedulingBatchAllocationEntity::getTenantId, header.getTenantId())
				.eq(PlnSchedulingBatchAllocationEntity::getFactoryCode, header.getFactoryCode())
				.in(PlnSchedulingBatchAllocationEntity::getIssueId, sourceIds));
		var batchIds = shares.stream().map(PlnSchedulingBatchAllocationEntity::getBatchId).collect(Collectors.toSet());
		require(!batchIds.isEmpty(), "缺少正式执行批分配");
		var byBatch = operations.selectList(new LambdaQueryWrapper<PlnSchedulingOperationEntity>()
				.eq(PlnSchedulingOperationEntity::getTaskId, header.getTaskId())
				.eq(PlnSchedulingOperationEntity::getTenantId, header.getTenantId())
				.eq(PlnSchedulingOperationEntity::getFactoryCode, header.getFactoryCode())
				.eq(PlnSchedulingOperationEntity::getLockStatus, true)
				.in(PlnSchedulingOperationEntity::getSchedulingBatchId, batchIds)).stream()
				.collect(Collectors.groupingBy(PlnSchedulingOperationEntity::getSchedulingBatchId));
		require(byBatch.keySet().equals(batchIds), "来源计划所分配的执行批缺少正式工序");
		var bySource = shares.stream().collect(Collectors.groupingBy(PlnSchedulingBatchAllocationEntity::getIssueId,
				Collectors.flatMapping(share -> byBatch.get(share.getBatchId()).stream(), Collectors.toList())));
		require(bySource.keySet().containsAll(sourceIds), "正式执行批缺少来源分配");
		return bySource;
	}

	/** 本批更新起止时间后，各计划分别按所分配的全部批次汇总。 */
	void updateTimes(Scope scope, List<PlnSchedulingOperationEntity> rows) {
		var header = scope.header();
		header.setScheduledStartTime(rows.stream().map(PlnSchedulingOperationEntity::getScheduledStartTime)
				.min(java.time.LocalDateTime::compareTo).orElseThrow());
		header.setScheduledEndTime(rows.stream().map(PlnSchedulingOperationEntity::getScheduledEndTime)
				.max(java.time.LocalDateTime::compareTo).orElseThrow());
		require(batches.updateById(header) == 1, "执行批排程时间更新失败");
	}

	private List<Long> batchIds(PlnIssueEntity source) {
		return allocations.selectList(new LambdaQueryWrapper<PlnSchedulingBatchAllocationEntity>()
				.eq(PlnSchedulingBatchAllocationEntity::getTaskId, source.getLockTaskId())
				.eq(PlnSchedulingBatchAllocationEntity::getIssueId, source.getId())
				.eq(PlnSchedulingBatchAllocationEntity::getTenantId, source.getTenantId())
				.eq(PlnSchedulingBatchAllocationEntity::getFactoryCode, source.getFactoryCode()))
				.stream().map(PlnSchedulingBatchAllocationEntity::getBatchId).distinct().toList();
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
