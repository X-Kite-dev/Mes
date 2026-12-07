package com.kitex.mom.qms.service.impl;

import com.kitex.mom.qms.dto.inspection.InspectionProcedureSourceContract;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.mapper.QmsQuantityWholeStageMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;

/** 随原采样及判定事务登记整笔实送的全检或抽样批接收证据。报表另核 MES 实际库存放行。 */
@Component
@RequiredArgsConstructor
class QmsQuantityWholeStageEvidence {

	private static final Set<String> ORDINARY_STAGES = Set.of("FIRST", "MIDDLE", "LAST");
	private final QmsQuantityWholeStageMapper mapper;

	/**
	 * 首样前在已锁定的原任务下尝试冻结实际点交。点交和方案不足时，原检验仍可按原流程办理。
	 * @param task 当前原事务中已核组织并加锁的工序检验任务
	 */
	void beforeSampling(QmsInspectionProcedureTaskEntity task) {
		if (!ordinary(task) || !"WAIT".equals(task.getStatus())) {
			return;
		}
		if (mapper.available() && mapper.start(task.getTenantId(), task.getFactoryCode(), task.getId())) {
			return;
		}
		if (mapper.samplingAvailable()) {
			mapper.startSampling(task.getTenantId(), task.getFactoryCode(), task.getId());
		}
	}

	/**
	 * 正式结果留存后核查完整全检或已冻结的抽样批接收。换批和不合格仍由原结果与处置链负责。
	 * @param task 同一原事务内已作正式判定的原任务
	 */
	void afterResult(QmsInspectionProcedureTaskEntity task) {
		if (!ordinary(task) || !"QUALIFIED".equals(task.getResult())) {
			return;
		}
		if (mapper.available() && mapper.confirm(task.getTenantId(), task.getFactoryCode(), task.getId())) {
			return;
		}
		if (mapper.samplingAvailable()) {
			mapper.confirmSampling(task.getTenantId(), task.getFactoryCode(), task.getId());
		}
	}

	private static boolean ordinary(QmsInspectionProcedureTaskEntity task) {
		return task.getLabelType() != null && ORDINARY_STAGES.contains(task.getLabelType())
				&& task.getSourceRequestId() != null
				&& task.getSourceRequestId().startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX);
	}
}
