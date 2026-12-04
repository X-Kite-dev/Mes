package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 将一笔新增成品入库量分给同一 APS 批次的冻结来源计划，已经确认的净入库量只读。 */
final class MesBatchInboundAllocation {

	private MesBatchInboundAllocation() {
	}

	/** 计划及手工工单沿建单冻结值校验数量，未记录口径的旧普通工单沿用可分割规则。 */
	static MaterialInboundAllocationMode mode(MesTaskEntity task) {
		if (task.getInboundAllocationMode() == null && (task.getApsBatchNo() == null || task.getApsBatchNo().isBlank())) {
			return MaterialInboundAllocationMode.PROPORTIONAL;
		}
		return MaterialInboundAllocationMode.fromCode(task.getInboundAllocationMode());
	}

	/**
	 * 入参按冻结的分摊顺序排列，返回同序的本次增量，单位与工单一致。
	 * 整件按顺序补足剩余额度，可分割物料沿用累计比例和八位小数。部分红冲可能集中在末行，下一笔仅补有缺口的行。
	 */
	static List<BigDecimal> additions(MaterialInboundAllocationMode mode,
			List<MesApsBatchAllocationEntity> sources, BigDecimal quantity) {
		mode.checkQuantity(quantity);
		BigDecimal capacity = BigDecimal.ZERO;
		BigDecimal booked = BigDecimal.ZERO;
		int previousSequence = 0;
		for (var source : sources) {
			BigDecimal limit = source.getAllocatedQuantity();
			BigDecimal old = bookedQuantity(source);
			if (limit == null || limit.signum() <= 0 || old.signum() < 0 || old.compareTo(limit) > 0) {
				throw new CheckedException("APS来源的冻结分配量或净入库量异常，请核对原批次");
			}
			if (mode == MaterialInboundAllocationMode.WHOLE_IN_ORDER) {
				mode.checkQuantity(limit);
				mode.checkQuantity(old);
				if (source.getAllocationSeq() == null || source.getAllocationSeq() <= previousSequence) {
					throw new CheckedException("整件分配需要唯一且递增的冻结来源顺序");
				}
				previousSequence = source.getAllocationSeq();
			}
			capacity = capacity.add(limit);
			booked = booked.add(old);
		}
		BigDecimal total = booked.add(quantity);
		if (quantity.signum() <= 0 || total.compareTo(capacity) > 0) {
			throw new CheckedException("本次入库量必须为正且不能超过APS来源剩余分配量");
		}

		List<BigDecimal> additions = new ArrayList<>(sources.size());
		if (mode == MaterialInboundAllocationMode.WHOLE_IN_ORDER) {
			// 只填各来源当前缺口，避免部分红冲后移动其他原通知已登记的份额。
			BigDecimal unassigned = quantity;
			for (var source : sources) {
				BigDecimal room = source.getAllocatedQuantity().subtract(bookedQuantity(source));
				BigDecimal share = unassigned.min(room);
				additions.add(share);
				unassigned = unassigned.subtract(share);
			}
			return additions;
		}
		BigDecimal assignedTarget = BigDecimal.ZERO;
		BigDecimal remaining = quantity;
		for (int i = 0; i < sources.size(); i++) {
			var source = sources.get(i);
			BigDecimal limit = source.getAllocatedQuantity();
			BigDecimal target = i == sources.size() - 1 ? total.subtract(assignedTarget)
					: total.multiply(limit).divide(capacity, 8, RoundingMode.HALF_UP);
			target = target.min(limit).max(BigDecimal.ZERO);
			assignedTarget = assignedTarget.add(target);
			BigDecimal delta = target.subtract(bookedQuantity(source)).max(BigDecimal.ZERO).min(remaining);
			additions.add(delta);
			remaining = remaining.subtract(delta);
		}
		// 多行比例舍入可能使末行达到上限，把余差顺序补到仍有冻结额度的来源行。
		for (int i = 0; remaining.signum() > 0 && i < sources.size(); i++) {
			var source = sources.get(i);
			BigDecimal available = source.getAllocatedQuantity().subtract(bookedQuantity(source)).subtract(additions.get(i));
			BigDecimal delta = available.min(remaining);
			additions.set(i, additions.get(i).add(delta));
			remaining = remaining.subtract(delta);
		}
		if (remaining.signum() != 0) {
			throw new CheckedException("APS来源分摊与本次入库量不守恒");
		}
		return additions;
	}

	private static BigDecimal bookedQuantity(MesApsBatchAllocationEntity source) {
		return Objects.requireNonNullElse(source.getInStockQuantity(), BigDecimal.ZERO);
	}
}
