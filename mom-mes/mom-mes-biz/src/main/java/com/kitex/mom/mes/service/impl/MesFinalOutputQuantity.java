package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mes.dto.MesExecutionContractDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;

import java.math.BigDecimal;

/** 末道工序的成品数量按接单时冻结的物料口径计量。中间工序沿用自己的报工单位。 */
final class MesFinalOutputQuantity {

	private MesFinalOutputQuantity() {
	}

	/** 原工序供计划取数，原派工控制待入库数量。旧数据任一端标为末道时都校验成品。 */
	static boolean wholeRequired(MesTaskEntity task, Boolean processLast, Boolean dispatchLast) {
		return wholeRequired(task, Boolean.TRUE.equals(processLast) || Boolean.TRUE.equals(dispatchLast));
	}

	/** 新派工尚无执行履历，末道标志来自当前工单已冻结的工序。 */
	static boolean wholeRequired(MesTaskEntity task, Boolean lastRoute) {
		return Boolean.TRUE.equals(lastRoute) && MesBatchInboundAllocation.mode(task) == MaterialInboundAllocationMode.WHOLE_IN_ORDER;
	}

	/**
	 * 在新派工出生前核对该班的实际数量及报工上限。分批时允许非整数上限，例如 1.5 可报 1 件。
	 * 一次报完时则要求含超报额度的必报量本身为整数，箱容量另由包装规则冻结时核对。
	 */
	static void validateDispatch(MesTaskEntity task, MesTaskArrangeEntity arrange, MesExecutionContractDTO contract) {
		if (!wholeRequired(task, arrange.getLastRoute())) {
			return;
		}
		String line = "工序【" + arrange.getProduceTaskCode() + "】班次【" + arrange.getShiftCode() + "】";
		if (arrange.getNoticeNum().stripTrailingZeros().scale() > 0) {
			throw new CheckedException(line + "的末道派工配额须为整件");
		}
		if (contract.getMaxSingleQuantity() != null && contract.getMaxSingleQuantity().compareTo(BigDecimal.ONE) < 0) {
			throw new CheckedException(line + "的单次报工上限不足一整件，请调整执行模板");
		}
		if (!Boolean.TRUE.equals(contract.getPartialReportAllowed())) {
			BigDecimal required = MesExecutionQuantityCompatibility.initialReportLimit(arrange.getNoticeNum(),
					contract.getOverReportAllowed(), contract.getOverReportRate());
			if (required.stripTrailingZeros().scale() > 0) {
				throw new CheckedException(line + "的一次必报量为 " + required.stripTrailingZeros().toPlainString()
						+ "，请核对超报比例或启用分批报工");
			}
		}
	}

	/** 旧小数报工允许扣除尾数，使剩余有效量恢复为整件。全部冲销沿原撤回流程办理。 */
	static String correctionBlocker(boolean whole, BigDecimal effective, BigDecimal correction) {
		BigDecimal remaining = effective.subtract(correction).stripTrailingZeros();
		if (whole && remaining.scale() > 0) {
			return "纠正后剩余 " + remaining.toPlainString()
					+ "，末道整件工单的剩余有效量须为整数";
		}
		return null;
	}
}
