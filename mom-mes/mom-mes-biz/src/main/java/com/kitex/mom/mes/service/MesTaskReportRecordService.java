package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.entity.MesTaskReportRecordEntity;

import java.util.List;

/**
 * 生产报工-操作明细
 *
 * @author kitex
 * @since 2025-05-06
 */
public interface MesTaskReportRecordService extends IService<MesTaskReportRecordEntity> {
	/**
	 * 为已授权的当前组织报工分页补充只读原派工主键。非报工流水和缺证原单保持为空。
	 * @param records 本页原报工操作明细
	 * @param tenant 当前认证租户
	 * @param factory 当前已授权实际工厂
	 */
	void fillOriginalDispatchIds(List<MesTaskReportRecordEntity> records, Long tenant, String factory);
}
