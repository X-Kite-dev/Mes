package com.kitex.mom.mes.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesUnreceivedNoticeVoid;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptDetailEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptEntity;
import com.kitex.mom.mes.mapper.MesTaskInWmsReceiptMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.service.MesInboundAllocationService;
import com.kitex.mom.oms.dto.OmsOrderLifeCycleDTO;
import com.kitex.mom.plan.feign.RemotePlnIssueService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Objects;

/** 按未收货原通知一次性释放报工和工单余额，再按永久冻结的来源清单确认 PLAN。 */
@Service
@RequiredArgsConstructor
public class MesUnreceivedNoticeService {

	private final MesTaskInWmsReceiptMapper receipts;
	private final MesTaskMapper tasks;
	private final MesTaskCommandGuard taskCommands;
	private final MesInboundAllocationService allocations;
	private final MesInboundPlanRelease planRelease;
	private final RemotePlnIssueService plan;
	private final JdbcTemplate db;
	private final PlatformTransactionManager transactions;

	/** 同号重投核原事实；PLAN 成功后丢响应时重发同一清单，不再使用当前工单重算。 */
	public MesUnreceivedNoticeVoid.Receipt receive(MesUnreceivedNoticeVoid event) {
		require(event != null && event.noticeId() != null && event.noticeId() > 0
				&& event.taskId() != null && event.taskId() > 0 && event.quantity() != null && event.quantity().signum() > 0
				&& event.tenantId() != null && event.tenantId() > 0
				&& Objects.equals(event.tenantId(), TenantContextHolder.getTenantId())
				&& !Boolean.TRUE.equals(TenantContextHolder.getTenantSkip())
				&& !Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())
				&& event.factoryCode() != null && !event.factoryCode().isBlank()
				&& Objects.equals(event.factoryCode(), FactoryContextHolder.getFactoryCode())
				&& event.warehouseCode() != null && !event.warehouseCode().isBlank()
				&& event.requestId() != null && !event.requestId().isBlank()
				&& event.fingerprint() != null && event.fingerprint().matches("[a-f0-9]{64}"),
				"仓库作废回执缺少原申请或组织不符");
		var tx = new TransactionTemplate(transactions);
		tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		Prepared original = Objects.requireNonNull(tx.execute(status -> release(event)));
		if (!original.confirmed()) {
			var callbacks = JSONUtil.toList(original.planPayload(), OmsOrderLifeCycleDTO.class);
			if (!callbacks.isEmpty()) {
				var response = plan.edit(callbacks);
				require(response != null && response.isOk() && Boolean.TRUE.equals(response.getData()),
						"报工占用已释放，来源计划回写待确认");
			}
			tx.executeWithoutResult(status -> require(db.update("""
					UPDATE mom_mes.mes_task_in_wms_receipt
					SET void_plan_confirmed_at=coalesce(void_plan_confirmed_at,localtimestamp)
					WHERE id=? AND tenant_id=? AND factory_code=? AND void_notice_id=? AND del_flag='0'
					""", original.receiptId(), event.tenantId(), event.factoryCode(), event.noticeId()) == 1,
					"来源计划已应答，MES 原申请仍待确认"));
		}
		return new MesUnreceivedNoticeVoid.Receipt(event, original.receiptId());
	}

	/** 正向入库、实物红冲和未收货作废在同一申请锁和工单锁内核账。 */
	private Prepared release(MesUnreceivedNoticeVoid event) {
		receipts.lockRequest(event.requestId());
		var receipt = receipts.selectOne(new LambdaQueryWrapper<MesTaskInWmsReceiptEntity>()
				.eq(MesTaskInWmsReceiptEntity::getTenantId, event.tenantId())
				.eq(MesTaskInWmsReceiptEntity::getFactoryCode, event.factoryCode())
				.eq(MesTaskInWmsReceiptEntity::getRequestId, event.requestId()).last("FOR UPDATE"));
		require(receipt != null && Objects.equals(receipt.getMesTaskId(), event.taskId())
				&& Objects.equals(receipt.getWarehouseCode(), event.warehouseCode())
				&& Objects.equals(receipt.getRequestFingerprint(), event.fingerprint())
				&& receipt.getInStockQuantity() != null && event.quantity().compareTo(receipt.getInStockQuantity()) == 0,
				"作废通知与 MES 原申请的工单、仓库、数量或指纹未核平");
		if (receipt.getVoidNoticeId() != null) {
			require(Objects.equals(receipt.getVoidNoticeId(), event.noticeId()), "该入库申请已有其他通知作废回执");
			String payload = db.queryForObject("""
					SELECT void_plan_payload FROM mom_mes.mes_task_in_wms_receipt
					WHERE id=? AND tenant_id=? AND factory_code=? AND void_notice_id=?
					""", String.class, receipt.getId(), event.tenantId(), event.factoryCode(), event.noticeId());
			return new Prepared(receipt.getId(), payload, receipt.getVoidPlanConfirmedAt() != null);
		}
		require((receipt.getReversedQuantity() == null || receipt.getReversedQuantity().signum() == 0)
				&& (receipt.getReversalStatus() == null || "ACTIVE".equals(receipt.getReversalStatus())),
				"已有实物红冲的通知不能再按未收货作废");
		var task = tasks.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getId, event.taskId()).eq(MesTaskEntity::getTenantId, event.tenantId())
				.eq(MesTaskEntity::getFactoryCode, event.factoryCode()).last("FOR UPDATE"));
		require(task != null && Objects.equals(task.getCode(), receipt.getMesTaskCode())
				&& task.getInStockNum() != null && task.getInStockNum().compareTo(event.quantity()) >= 0
				&& task.getUnInStockNum() != null && task.getUnInStockNum().signum() >= 0,
				"工单归属或成品入库余额与作废通知不符");
		taskCommands.requireApsInboundMutationOpen(task, null);
		BigDecimal occupied = allocations.activeByTask(task.getCode(), task.getFactoryCode(), true).stream()
				.filter(line -> Objects.equals(line.getReceiptId(), receipt.getId()))
				.map(MesTaskInWmsReceiptDetailEntity::getAllocatedQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
		require(occupied.compareTo(event.quantity()) == 0, "原报工分配与整单作废数量不符");
		var source = new MesInboundPlanRelease.Origin("MES:IN_WMS_VOID:", event.noticeId().toString(),
				event.requestId(), "WMS成品通知未收货作废", "仓库未登记入库");
		String payload = JSONUtil.toJsonStr(planRelease.allocate(task, receipt, event.quantity(), source));
		task.setInStockNum(task.getInStockNum().subtract(event.quantity()));
		task.setUnInStockNum(task.getUnInStockNum().add(event.quantity()));
		require(tasks.updateById(task) == 1, "工单入库余额释放失败");
		require(db.update("""
				UPDATE mom_mes.mes_task_in_wms_receipt SET void_notice_id=?, void_plan_payload=?
				WHERE id=? AND tenant_id=? AND factory_code=? AND void_notice_id IS NULL AND del_flag='0'
				""", event.noticeId(), payload, receipt.getId(), event.tenantId(), event.factoryCode()) == 1,
				"原入库回执未确认作废，已回滚本次释放");
		return new Prepared(receipt.getId(), payload, false);
	}

	private record Prepared(Long receiptId, String planPayload, boolean confirmed) {
	}

	private void require(boolean value, String message) {
		if (!value) {
			throw new CheckedException(message);
		}
	}
}
