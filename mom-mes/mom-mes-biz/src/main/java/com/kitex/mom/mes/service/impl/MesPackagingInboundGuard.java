package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptDetailEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.mapper.MesTaskInWmsCommandMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.service.MesInboundAllocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 车间拆箱、重组时按原报工检查尚归入库申请的实物，与入库及红冲共用工单行锁。 */
@Service
@RequiredArgsConstructor
public class MesPackagingInboundGuard {
	private final MesProductionTaskLock productionLocks;
	private final MesTaskMapper tasks;
	private final MesTaskReportMapper reports;
	private final MesInboundAllocationService allocations;
	private final MesTaskInWmsCommandMapper commands;

	/**
	 * 先按固定次序锁生产工单，再锁箱和成员，避免与封箱、入库等操作倒序等待。
	 * 历史未关联生产工单的独立包装不占任何报工来源。已发仓但结果未知的工单须按原请求核实。
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Map<String, Map<Long, BigDecimal>> lock(String factory, String boxTask, List<MesWrapRecordEntity> records) {
		Set<String> codes = new TreeSet<>();
		if (boxTask != null && !boxTask.isBlank()) {
			codes.add(boxTask);
		}
		for (MesWrapRecordEntity record : records) {
			String code = taskCode(record, boxTask);
			if (code != null) {
				codes.add(code);
			}
		}
		Map<String, Map<Long, BigDecimal>> result = new HashMap<>();
		Long tenant = TenantContextHolder.getTenantId();
		for (String code : codes) {
			productionLocks.lock(code);
			var owners = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
					.eq(MesTaskEntity::getTenantId, tenant)
					.eq(MesTaskEntity::getFactoryCode, factory)
					.eq(MesTaskEntity::getCode, code)
					.orderByAsc(MesTaskEntity::getId)
					.last("LIMIT 2 FOR UPDATE"));
			if (owners.size() != 1) {
				throw new CheckedException("包装来源工单未唯一归属当前工厂，请核对原箱及工单 " + code);
			}
			MesTaskEntity task = owners.get(0);
			result.put(code, verifiedAllocations(task));
		}
		return result;
	}

	/** 在调用方事务内核清同一张工单的报工净分配。办理拆箱时调用方已持根锁，查询时只取读快照。 */
	Map<Long, BigDecimal> verifiedAllocations(MesTaskEntity task) {
		String code = task.getCode();
		String factory = task.getFactoryCode();
		Long tenant = task.getTenantId();
		if (commands.hasUnconfirmedOutbound(tenant, factory, task.getId())) {
			throw new CheckedException("工单 " + code + " 有已发仓但尚未确认的成品入库申请，请先按原请求核对");
		}
		Map<Long, BigDecimal> byReport = new HashMap<>();
		BigDecimal total = BigDecimal.ZERO;
		for (MesTaskInWmsReceiptDetailEntity entry : allocations.activeByTask(code, factory, false)) {
			if (entry.getReportId() == null) {
				throw new CheckedException("成品入库分配缺少原报工，请先核对工单 " + code);
			}
			byReport.merge(entry.getReportId(), entry.getAllocatedQuantity(), BigDecimal::add);
			total = total.add(entry.getAllocatedQuantity());
		}
		if (total.compareTo(Objects.requireNonNullElse(task.getInStockNum(), BigDecimal.ZERO)) != 0) {
			throw new CheckedException("工单 " + code + " 的成品入库量与报工分配不符，请先查原申请与红冲回执");
		}
		return byReport;
	}

	/** 只用锁后重读的当前成员。入库按报工分配，无法判明同笔报工多个箱中哪件已交仓。 */
	public void requireAvailable(Map<String, Map<Long, BigDecimal>> occupied, String factory, String boxTask,
			Collection<MesWrapRecordEntity> records) {
		if (boxTask != null && !boxTask.isBlank() && !occupied.containsKey(boxTask)) {
			throw new CheckedException("箱单的来源工单已变化，请重新读取箱单");
		}
		Map<Long, MesTaskReportEntity> originals = new HashMap<>();
		List<Long> ids = records.stream()
				.map(MesWrapRecordEntity::getReportId)
				.filter(Objects::nonNull)
				.distinct()
				.toList();
		if (!ids.isEmpty()) {
			for (var original : reports.selectList(new LambdaQueryWrapper<MesTaskReportEntity>()
					.select(MesTaskReportEntity::getId, MesTaskReportEntity::getTaskCode)
					.eq(MesTaskReportEntity::getTenantId, TenantContextHolder.getTenantId())
					.eq(MesTaskReportEntity::getFactoryCode, factory)
					.in(MesTaskReportEntity::getId, ids))) {
				originals.put(original.getId(), original);
			}
		}
		for (MesWrapRecordEntity record : records) {
			String code = taskCode(record, boxTask);
			if (code == null) {
				if (!occupied.isEmpty()) {
					throw new CheckedException("箱内成员缺少生产来源，请核对原箱");
				}
				continue;
			}
			if (record.getReportId() != null) {
				var report = originals.get(record.getReportId());
				if (report == null || !code.equals(report.getTaskCode())) {
					throw new CheckedException("箱内成员与原报工的工单或组织不一致，请核对原箱");
				}
			}
			Map<Long, BigDecimal> byReport = occupied.get(code);
			if (byReport == null) {
				throw new CheckedException("包装来源工单已变化，请重新读取箱内成员");
			}
			if (record.getReportId() == null && !byReport.isEmpty()) {
				throw new CheckedException("箱内成员缺少报工号，无法核清与本工单成品入库的关系");
			}
			BigDecimal quantity = byReport.get(record.getReportId());
			if (quantity != null) {
				throw new CheckedException("原报工 " + record.getReportId() + " 仍有入库占用 "
						+ quantity.stripTrailingZeros().toPlainString()
						+ "，请先在原成品通知核对；未收货可作废，已过账按原入库单红冲");
			}
		}
	}

	private static String taskCode(MesWrapRecordEntity record, String boxTask) {
		if (record.getTaskCode() != null && !record.getTaskCode().isBlank()) {
			return record.getTaskCode();
		}
		if (boxTask != null && !boxTask.isBlank()) {
			return boxTask;
		}
		if (record.getReportId() != null) {
			throw new CheckedException("包装已关联报工但缺少来源工单，请先核对原件");
		}
		return null;
	}
}
