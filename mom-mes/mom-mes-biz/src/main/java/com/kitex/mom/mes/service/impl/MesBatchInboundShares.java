package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 保存一次成品通知的来源计划份额，部分红冲和整单作废共用这份不可变的入库依据。 */
final class MesBatchInboundShares {

	private static final ObjectMapper JSON = new ObjectMapper();

	private MesBatchInboundShares() {
	}

	/**
	 * 一条实际的正向计划回写，单位与成品一致。
	 *
	 * @param allocationId 冻结的 MES 批次分配行
	 * @param issueId 来源计划主键
	 * @param issueNo 来源计划号
	 * @param quantity 本通知向此计划回写的正数
	 * @param priorReleased 迁移时已有原红冲回执证明的已释放数量，新通知为零
	 */
	private record Share(Long allocationId, Long issueId, String issueNo, BigDecimal quantity, BigDecimal priorReleased) {
	}

	/** 当前事件需要从指定计划扣减的正数量。 */
	record Release(MesApsBatchAllocationEntity allocation, BigDecimal quantity) {
	}

	/** 预览与提交共用同一套来源身份、净入库余额及分摊校验。提交时在工单锁内重新计算。 */
	static List<BigDecimal> additions(MesTaskEntity task, List<MesApsBatchAllocationEntity> allocations,
			BigDecimal quantity) {
		index(task, allocations);
		BigDecimal booked = allocations.stream().map(MesApsBatchAllocationEntity::getInStockQuantity)
				.filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
		require(booked.compareTo(Objects.requireNonNullElse(task.getInStockNum(), BigDecimal.ZERO)) == 0,
				"APS来源计划的净入库量与原工单不一致，请先核对原入库回执");
		return MesBatchInboundAllocation.additions(MesBatchInboundAllocation.mode(task), allocations, quantity);
	}

	/**
	 * 按实际传给 PLAN 的增量保存本次申请的分配依据。
	 *
	 * @param task 原 APS 工单
	 * @param allocations 按原分配顺序排列的来源行
	 * @param additions 与来源行一一对应的本次入库增量
	 * @return 随正向 MES 回执保存的有序份额，只含本次获分的来源
	 */
	static String freeze(MesTaskEntity task, List<MesApsBatchAllocationEntity> allocations, List<BigDecimal> additions) {
		index(task, allocations);
		List<Share> shares = new ArrayList<>();
		for (int i = 0; i < allocations.size(); i++) {
			var row = allocations.get(i);
			var delta = additions.get(i);
			if (delta.signum() > 0) {
				shares.add(new Share(row.getId(), row.getIssueId(), row.getIssueNo(), delta, BigDecimal.ZERO));
			}
		}
		try {
			return JSON.writeValueAsString(shares);
		} catch (JsonProcessingException e) {
			throw new CheckedException("成品入库的来源计划分摊无法冻结", e);
		}
	}

	/**
	 * 原申请锁和工单行锁内核账。先扣除历史已确认份额，再逆序释放本通知剩余份额。
	 *
	 * @param task 原工单
	 * @param receipt 已锁定的原 MES 入库申请
	 * @param allocations 当前工单的全部冻结分配行
	 * @param quantity 本次部分红冲量或未收货整单作废量
	 * @return 本次应回写的计划及数量。原件不全或任一余额异常时拒绝整笔操作
	 */
	static List<Release> release(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt,
			List<MesApsBatchAllocationEntity> allocations, BigDecimal quantity) {
		require(quantity != null && quantity.signum() > 0 && receipt.getVoidNoticeId() == null,
				"已作废的入库申请或无效数量不能释放来源计划份额");
		var balances = balances(task, receipt, allocations);
		BigDecimal remaining = quantity;
		List<Release> result = new ArrayList<>();
		for (int i = balances.size() - 1; i >= 0 && remaining.signum() > 0; i--) {
			var line = balances.get(i);
			BigDecimal amount = line.remaining().min(remaining);
			if (amount.signum() > 0) {
				var row = line.allocation();
				require(row.getInStockQuantity() != null && row.getInStockQuantity().compareTo(amount) >= 0,
						"来源计划当前余额不足以释放本通知的原份额，请核对历史回写");
				result.add(new Release(row, amount));
				remaining = remaining.subtract(amount);
			}
		}
		require(remaining.signum() == 0, "原通知计划份额不足以完成本次释放");
		return result;
	}

	/** 本申请在一张来源计划上的原始分配与 MES 净量，单位同成品。 */
	record Balance(MesApsBatchAllocationEntity allocation, BigDecimal original, BigDecimal remaining) {
	}

	/** 核对历史回冲的逐计划基数，再按冻结顺序还原当前申请余额。办理和只读核对共用此口径。 */
	static List<Balance> balances(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt,
			List<MesApsBatchAllocationEntity> allocations) {
		require(Objects.equals(task.getId(), receipt.getMesTaskId())
				&& Objects.equals(task.getTenantId(), receipt.getTenantId())
				&& Objects.equals(task.getFactoryCode(), receipt.getFactoryCode())
				&& Objects.equals(task.getCode(), receipt.getMesTaskCode())
				&& Objects.equals(task.getApsBatchNo(), receipt.getApsBatchNo()), "成品入库申请与原工单的批次或组织不符");
		require(receipt.getApsPlanShares() != null, "原入库申请缺少可核实的计划分摊，请核对第 438 节及原 PLAN 回执");
		List<Share> shares;
		try {
			shares = JSON.readValue(receipt.getApsPlanShares(), new TypeReference<>() {});
		} catch (JsonProcessingException e) {
			throw new CheckedException("原入库申请的计划分摊格式异常", e);
		}
		require(shares != null && !shares.isEmpty(), "原入库申请缺少来源计划");
		var rows = index(task, allocations);
		var seen = new HashSet<Long>();
		BigDecimal original = BigDecimal.ZERO;
		BigDecimal prior = BigDecimal.ZERO;
		for (var share : shares) {
			var row = share == null ? null : rows.get(share.allocationId());
			require(row != null && seen.add(share.allocationId()) && Objects.equals(row.getIssueId(), share.issueId())
					&& Objects.equals(row.getIssueNo(), share.issueNo()), "原入库申请的计划身份与批次分配不符");
			require(share.quantity() != null && share.quantity().signum() > 0 && share.quantity().compareTo(row.getAllocatedQuantity()) <= 0
					&& share.priorReleased() != null && share.priorReleased().signum() >= 0
					&& share.priorReleased().compareTo(share.quantity()) <= 0, "原入库申请的计划份额异常");
			original = original.add(share.quantity());
			prior = prior.add(share.priorReleased());
		}
		BigDecimal alreadyReleased = Objects.requireNonNullElse(receipt.getReversedQuantity(), BigDecimal.ZERO);
		require(receipt.getInStockQuantity() != null && original.compareTo(receipt.getInStockQuantity()) == 0
				&& alreadyReleased.compareTo(prior) >= 0 && alreadyReleased.compareTo(original) <= 0, "原入库申请与计划可退份额不守恒");

		boolean voided = receipt.getVoidNoticeId() != null;
		require(!voided || alreadyReleased.signum() == 0, "同一通知同时存在未收货作废与实物红冲");
		BigDecimal skip = alreadyReleased.subtract(prior);
		var result = new ArrayList<Balance>();
		for (int i = shares.size() - 1; i >= 0; i--) {
			var share = shares.get(i);
			BigDecimal available = share.quantity().subtract(share.priorReleased());
			BigDecimal used = available.min(skip);
			skip = skip.subtract(used);
			result.add(new Balance(rows.get(share.allocationId()), share.quantity(),
					voided ? BigDecimal.ZERO : available.subtract(used)));
		}
		Collections.reverse(result);
		return result;
	}

	/** 同编码计划可能来自其他组织或批次，必须核对工单、批次及分配行主键。 */
	private static Map<Long, MesApsBatchAllocationEntity> index(MesTaskEntity task, List<MesApsBatchAllocationEntity> allocations) {
		require(task.getId() != null && task.getTenantId() != null && task.getApsBatchId() != null
				&& StrUtil.isAllNotBlank(task.getCode(), task.getFactoryCode(), task.getApsBatchNo(),
						task.getApsBatchFingerprint()), "APS 工单缺少组织、批次或原指纹");
		Map<Long, MesApsBatchAllocationEntity> rows = new HashMap<>();
		var issues = new HashSet<Long>();
		var sequences = new HashSet<Integer>();
		for (var row : allocations) {
			require(Objects.equals(task.getTenantId(), row.getTenantId())
					&& Objects.equals(task.getFactoryCode(), row.getFactoryCode())
					&& Objects.equals(task.getId(), row.getMesTaskId())
					&& Objects.equals(task.getCode(), row.getMesTaskCode())
					&& Objects.equals(task.getApsBatchId(), row.getApsBatchId())
					&& Objects.equals(task.getApsBatchNo(), row.getApsBatchNo())
					&& Objects.equals(task.getApsBatchFingerprint(), row.getApsBatchFingerprint()),
					"APS 来源计划分配与原工单、批次或组织不符");
			require(row.getAllocatedQuantity() != null && row.getAllocatedQuantity().signum() > 0,
					"APS 来源计划缺少有效的原分配量");
			require(row.getId() != null && row.getIssueId() != null && StrUtil.isNotBlank(row.getIssueNo())
					&& row.getAllocationSeq() != null && sequences.add(row.getAllocationSeq())
					&& issues.add(row.getIssueId()) && rows.putIfAbsent(row.getId(), row) == null,
					"APS 来源计划分配身份或顺序缺失、重复");
		}
		return rows;
	}

	private static void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
