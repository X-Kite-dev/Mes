package com.kitex.mom.tpm.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.mom.tpm.entity.TpmCheckRecordEntity;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.tpm.mapper.TpmCheckRecordMapper;
import com.kitex.mom.tpm.service.TpmCheckRecordService;
import com.kitex.mom.tpm.service.TpmCheckTaskDetailsService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 点/巡检记录
 *
 * @author kitex
 * @date 2025-02-18 17:46:05
 */
@Service
@AllArgsConstructor
public class TpmCheckRecordServiceImpl extends ServiceImpl<TpmCheckRecordMapper, TpmCheckRecordEntity> implements TpmCheckRecordService {

	private final TpmCheckTaskDetailsService taskDetails;
	private final TpmInspectionAccess inspectionAccess;

	/** 先核记录的实际组织，再读其永久关联的任务快照。任务编号可在不同工厂重复使用。 */
	@Override
	public TpmCheckRecordEntity getRecordById(Long id) {
		var scope = inspectionAccess.current(false);
		var record = getOne(new LambdaQueryWrapper<TpmCheckRecordEntity>()
				.eq(TpmCheckRecordEntity::getTenantId, scope.tenant())
				.eq(TpmCheckRecordEntity::getFactoryCode, scope.factory())
				.eq(TpmCheckRecordEntity::getId, id));
		if (record == null) {
			throw new CheckedException("当前工厂未找到点巡检记录");
		}
		record.setDetailsList(taskDetails.forTask(record.getTaskId()));
		return record;
	}
}
