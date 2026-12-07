package com.kitex.mom.mes.service.impl;

import com.kitex.mom.mes.dto.RouteProcessDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** 工单列表与详情共用的原工序进度。需求和实绩只使用已记录的工序数量。 */
final class MesOperationProgress {

	private MesOperationProgress() {
	}

	/**
	 * 从实际工序任务读取身份、状态和原始数量，百分比仅使用有效分子与正分母。
	 *
	 * @param task 已核实际组织的工序任务
	 * @return 可回核原工序及其数量的展示数据
	 */
	static RouteProcessDTO from(MesProduceTaskEntity task) {
		var process = new RouteProcessDTO();
		process.setProduceTaskId(task.getId());
		process.setTenantId(task.getTenantId());
		process.setFactoryCode(task.getFactoryCode());
		process.setProduceTaskCode(task.getCode());
		process.setTaskCode(task.getTaskCode());
		process.setMatCode(task.getMatCode());
		process.setMatName(task.getMatName());
		process.setMatSpec(task.getMatSpec());
		process.setWorksiteCodes(task.getWorksiteCodes());
		process.setWorksiteNames(task.getWorksiteNames());
		process.setProcessCode(task.getRouteCode());
		process.setProcessName(task.getRouteName());
		process.setSourceRouteNodeCode(task.getSourceRouteNodeCode());
		process.setRouteExecutionSchemaVersion(task.getRouteExecutionSchemaVersion());
		process.setPredecessorNodeCodes(task.getPredecessorNodeCodes());
		process.setSuccessorNodeCodes(task.getSuccessorNodeCodes());
		process.setStatus(task.getStatus());
		process.setPredecessorCodes(task.getPredecessorCodes());
		process.setSuccessorCodes(task.getSuccessorCodes());
		process.setOverlapEnabled(task.getOverlapEnabled());
		process.setTransferBatchQuantity(task.getTransferBatchQuantity());

		BigDecimal completed = nonnegative(task.getCompleteNum());
		BigDecimal required = nonnegative(task.getNoticeNum());
		process.setFinishNum(completed);
		process.setNoticeNum(required);
		process.setPercent(completionPercent(completed, required));
		return process;
	}

	/**
	 * 计算工单或工序的实际完成率。原数量缺失、分母为零时不出比例，超额完成保留原比例。
	 *
	 * @param completed 已确认的非负完成量，允许为空
	 * @param required 已确认的非负需求量，允许为空
	 * @return 实际百分比，缺有效原数量时为空
	 */
	static BigDecimal completionPercent(BigDecimal completed, BigDecimal required) {
		if (completed == null || required == null || required.signum() <= 0) {
			return null;
		}
		return completed.movePointRight(2).divide(required, 2, RoundingMode.HALF_UP);
	}

	/**
	 * 核定多前序的展示累计量。所有直接前序均有已记录的完成量时，取最小值。
	 *
	 * @param predecessors 当前冻结节点的直接前序
	 * @return 前序累计量，无前序或任一前序缺量时为空
	 */
	static BigDecimal minimumKnownCompleted(List<MesProduceTaskEntity> predecessors) {
		BigDecimal minimum = null;
		for (MesProduceTaskEntity predecessor : predecessors) {
			BigDecimal completed = nonnegative(predecessor.getCompleteNum());
			if (completed == null) {
				return null;
			}
			minimum = minimum == null ? completed : minimum.min(completed);
		}
		return minimum;
	}

	/** 负值或缺失属于不可用实绩，不能当成真实零。 */
	static BigDecimal nonnegative(BigDecimal quantity) {
		return quantity != null && quantity.signum() >= 0 ? quantity : null;
	}
}
