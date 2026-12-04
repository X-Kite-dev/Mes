package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesTaskReportUnqualifiedMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** 数量、包装数量报工共用的前序交接余额，按原工单实际路线节点及产品基本单位计算。 */
@Component
@RequiredArgsConstructor
public class MesPredecessorReportQuantity {

	private final MesTaskReportUnqualifiedMapper defects;

	/**
	 * 首序和逐标识模式返回空。汇合节点以全部直接前序中已到转移时刻的最小放行量为限，
	 * 再扣本节点所有派工的有效合格量和直接不良量。用于预览时余额仅代表查询时刻。
	 */
	public BigDecimal available(ReportModeEnum mode, MesProduceTaskEntity current,
			List<MesProduceTaskEntity> predecessors) {
		if ((mode != ReportModeEnum.QUANTITY && mode != ReportModeEnum.PACKAGE_QUANTITY)
				|| predecessors.isEmpty()) {
			return null;
		}
		LocalDateTime now = LocalDateTime.now();
		BigDecimal released = predecessors.stream()
				.map(row -> row.getTransferReleasedTime() != null && !row.getTransferReleasedTime().isAfter(now)
						? Objects.requireNonNullElse(row.getQualityReleasedNum(), BigDecimal.ZERO) : BigDecimal.ZERO)
				.min(BigDecimal::compareTo).orElseThrow();
		BigDecimal completed = Objects.requireNonNullElse(current.getCompleteNum(), BigDecimal.ZERO);
		BigDecimal defective = defects.reportedAtNode(current.getTenantId(), current.getFactoryCode(),
				current.getTaskCode(), current.getCode());
		if (defective == null || completed.signum() < 0 || released.signum() < 0) {
			throw new CheckedException("工序报工或前序放行数量异常，请核对原记录");
		}
		return released.subtract(completed).subtract(defective).max(BigDecimal.ZERO);
	}

	/** 新合格及直接不良报工在同一原工单锁内复核，多个派工共享本节点余额。 */
	public void requireAvailable(ReportModeEnum mode, MesExecutionNodeReader.NodeContext node, BigDecimal requested) {
		BigDecimal available = available(mode, node.current(), node.predecessors());
		if (available != null && (requested == null || requested.compareTo(available) > 0)) {
			throw new CheckedException("本次报工超过前序可用量 " + available.stripTrailingZeros().toPlainString());
		}
	}
}
