package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.tpm.entity.TpmCheckTaskDetailsEntity;
import com.kitex.mom.tpm.entity.TpmCheckTaskEntity;

import java.util.List;

/** 点巡检任务创建时冻结检项，后续处理和历史查阅使用同一原件。 */
public interface TpmCheckTaskDetailsService extends IService<TpmCheckTaskDetailsEntity> {

	/** 在原任务的建单事务内写入全部检项。归属取自已保存的原任务。 */
	void saveForTask(TpmCheckTaskEntity task, List<TpmCheckTaskDetailsEntity> snapshots);

	/** 按已核对组织权限的原任务主键取明细；历史归属待核或明细缺失时提示办理人。 */
	List<TpmCheckTaskDetailsEntity> forTask(Long taskId);
}
