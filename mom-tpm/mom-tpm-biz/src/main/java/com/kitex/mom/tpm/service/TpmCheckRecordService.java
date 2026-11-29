package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.tpm.entity.TpmCheckRecordEntity;

/** 查询点巡检办理记录及其对应的原任务。 */
public interface TpmCheckRecordService extends IService<TpmCheckRecordEntity> {

	/** 按当前工厂的记录主键读取原任务检项及判定结果。 */
	TpmCheckRecordEntity getRecordById(Long id);
}
