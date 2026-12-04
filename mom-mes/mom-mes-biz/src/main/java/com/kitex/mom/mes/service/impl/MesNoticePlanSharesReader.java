package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesNoticePlanShares;
import com.kitex.mom.mes.dto.MesNoticePlanShares.State;
import com.kitex.mom.mes.dto.MesReceiptReversalBasis;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesFinishedGoodsReceiptReverseInboxEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptEntity;
import com.kitex.mom.mes.mapper.MesApsBatchAllocationMapper;
import com.kitex.mom.mes.mapper.MesFinishedGoodsReceiptReverseInboxMapper;
import com.kitex.mom.mes.mapper.MesTaskInWmsReceiptMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/** 按本次通知的冻结原件核来源份额。读同一数据库快照，避免将两次红冲的中间状态拼成一笔。 */
@Service
@RequiredArgsConstructor
public class MesNoticePlanSharesReader {

	private final MesActualFactoryAccessService access;
	private final MesTaskMapper tasks;
	private final MesTaskInWmsReceiptMapper receipts;
	private final MesApsBatchAllocationMapper allocations;
	private final MesFinishedGoodsReceiptReverseInboxMapper reversalInbox;

	/** 核对工单与仓库实际原件，返回 MES 已释放和剩余量。缺少原分摊的历史单显式标为待核。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesNoticePlanShares.View read(MesNoticePlanShares.Origin origin) {
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		if (origin == null || tenant == null || !tenant.equals(origin.tenantId()) || !factory.equals(origin.factoryCode())
				|| origin.noticeId() == null || origin.noticeId() <= 0 || origin.taskId() == null || origin.taskId() <= 0
				|| StrUtil.hasBlank(origin.requestId(), origin.warehouseCode(), origin.fingerprint())
				|| !origin.fingerprint().matches("[a-fA-F0-9]{64}") || origin.quantity() == null || origin.quantity().signum() <= 0) {
			throw new CheckedException("请从当前工厂的原成品通知核对计划分摊");
		}
		var task = tasks.selectOne(new LambdaQueryWrapper<MesTaskEntity>().eq(MesTaskEntity::getId, origin.taskId())
				.eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory));
		var receipt = receipts.selectOne(new LambdaQueryWrapper<MesTaskInWmsReceiptEntity>()
				.eq(MesTaskInWmsReceiptEntity::getTenantId, tenant).eq(MesTaskInWmsReceiptEntity::getFactoryCode, factory)
				.eq(MesTaskInWmsReceiptEntity::getRequestId, origin.requestId()));
		if (task == null || receipt == null || !Objects.equals(task.getId(), receipt.getMesTaskId())
				|| !Objects.equals(task.getCode(), receipt.getMesTaskCode())
				|| !origin.warehouseCode().equals(receipt.getWarehouseCode())
				|| !origin.fingerprint().equals(receipt.getRequestFingerprint()) || receipt.getInStockQuantity() == null
				|| origin.quantity().compareTo(receipt.getInStockQuantity()) != 0
				|| (receipt.getVoidNoticeId() != null && !origin.noticeId().equals(receipt.getVoidNoticeId()))) {
			throw new CheckedException("仓库通知与 MES 入库申请的归属、指纹或数量尚未核平");
		}
		String batch = task.getApsBatchNo();
		State state;
		List<MesNoticePlanShares.Row> rows = List.of();
		String allocationModeLabel = null;
		if (StrUtil.isBlank(batch) && StrUtil.isBlank(receipt.getApsBatchNo()) && receipt.getApsPlanShares() == null) {
			state = State.NO_BATCH;
		} else if (StrUtil.isBlank(batch) || !batch.equals(receipt.getApsBatchNo()) || receipt.getApsPlanShares() == null) {
			state = State.UNVERIFIED;
		} else {
			var sources = allocations.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
					.eq(MesApsBatchAllocationEntity::getTenantId, tenant).eq(MesApsBatchAllocationEntity::getFactoryCode, factory)
					.eq(MesApsBatchAllocationEntity::getMesTaskId, task.getId())
					.orderByAsc(MesApsBatchAllocationEntity::getAllocationSeq));
			state = State.ACTIVE;
			if (receipt.getVoidNoticeId() != null) {
				state = receipt.getVoidPlanConfirmedAt() == null ? State.VOID_PENDING : State.VOIDED;
			}
			rows = noticeRows(task, receipt, sources);
			allocationModeLabel = MesBatchInboundAllocation.mode(task).getLabel();
		}
		// 普通通知也可核对实际红冲收件。分摊份额与收件原件是两个独立的事实。
		String reversalBasis = state == State.NO_BATCH || state == State.ACTIVE ? reversalBasis(origin, receipt) : null;
		return new MesNoticePlanShares.View(tenant.toString(), factory, origin.noticeId().toString(),
				origin.taskId().toString(), origin.requestId(), batch, state, rows, allocationModeLabel, reversalBasis);
	}

	/** 原永久收件随来源扣量、回执及工单事务提交。历史仅有累计量时保留原分摊，逐笔比较待核。 */
	private String reversalBasis(MesNoticePlanShares.Origin origin, MesTaskInWmsReceiptEntity receipt) {
		BigDecimal reversed = receipt.getReversedQuantity();
		if (reversed == null || reversed.signum() <= 0) {
			return null;
		}
		var confirmed = reversalInbox.selectList(new LambdaQueryWrapper<MesFinishedGoodsReceiptReverseInboxEntity>()
				.select(MesFinishedGoodsReceiptReverseInboxEntity::getCorrectionId,
						MesFinishedGoodsReceiptReverseInboxEntity::getEventId, MesFinishedGoodsReceiptReverseInboxEntity::getFingerprint,
						MesFinishedGoodsReceiptReverseInboxEntity::getReversedQuantity)
				.eq(MesFinishedGoodsReceiptReverseInboxEntity::getTenantId, origin.tenantId())
				.eq(MesFinishedGoodsReceiptReverseInboxEntity::getFactoryCode, origin.factoryCode())
				.eq(MesFinishedGoodsReceiptReverseInboxEntity::getMesTaskId, origin.taskId())
				.eq(MesFinishedGoodsReceiptReverseInboxEntity::getMesReceiptId, receipt.getId())
				.eq(MesFinishedGoodsReceiptReverseInboxEntity::getWmsNoticeId, origin.noticeId())
				.eq(MesFinishedGoodsReceiptReverseInboxEntity::getSourceMesInboundRequestId, origin.requestId())
				.isNotNull(MesFinishedGoodsReceiptReverseInboxEntity::getAcceptedTime)
				.isNotNull(MesFinishedGoodsReceiptReverseInboxEntity::getReceiptJson)
				.last("LIMIT " + (MesReceiptReversalBasis.MAX_EVENTS + 1)));
		var events = confirmed.stream().map(row -> new MesReceiptReversalBasis.Event(row.getCorrectionId(),
				row.getEventId(), row.getFingerprint(), row.getReversedQuantity())).toList();
		return MesReceiptReversalBasis.fingerprint(events, reversed);
	}

	/** 原回执只记发生额。核平原回执和整批计划量后，未获本次份额的来源才可显示零。 */
	private static List<MesNoticePlanShares.Row> noticeRows(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt,
			List<MesApsBatchAllocationEntity> sources) {
		var balances = new HashMap<Long, MesBatchInboundShares.Balance>();
		for (var line : MesBatchInboundShares.balances(task, receipt, sources)) {
			balances.put(line.allocation().getId(), line);
		}
		var total = sources.stream().map(MesApsBatchAllocationEntity::getAllocatedQuantity)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		if (task.getNoticeNum() == null || total.compareTo(task.getNoticeNum()) != 0) {
			throw new CheckedException("冻结来源计划量与原工单数量不符，请核对原批次");
		}
		var rows = new ArrayList<MesNoticePlanShares.Row>(sources.size());
		for (var source : sources) {
			var balance = balances.get(source.getId());
			var original = balance == null ? BigDecimal.ZERO : balance.original();
			var remaining = balance == null ? BigDecimal.ZERO : balance.remaining();
			rows.add(new MesNoticePlanShares.Row(source.getIssueId().toString(), source.getIssueNo(),
					decimal(original), decimal(original.subtract(remaining)), decimal(remaining),
					source.getAllocationSeq(), decimal(source.getAllocatedQuantity())));
		}
		return rows;
	}

	private static String decimal(BigDecimal amount) {
		return amount.stripTrailingZeros().toPlainString();
	}
}
