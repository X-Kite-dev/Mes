package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.tpm.entity.TpmCheckTaskDetailsEntity;
import com.kitex.mom.tpm.entity.TpmCheckTaskEntity;
import com.kitex.mom.tpm.mapper.TpmCheckTaskDetailsMapper;
import com.kitex.mom.tpm.service.TpmCheckTaskDetailsService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 点/巡检任务详情
 *
 * @author kitex
 * @date 2025-02-18 17:51:20
 */
@Service
public class TpmCheckTaskDetailsServiceImpl extends ServiceImpl<TpmCheckTaskDetailsMapper, TpmCheckTaskDetailsEntity>
		implements TpmCheckTaskDetailsService {

	@Override
	public void saveForTask(TpmCheckTaskEntity task, List<TpmCheckTaskDetailsEntity> snapshots) {
		if (task.getId() == null || StrUtil.isBlank(task.getTaskCode()) || snapshots.isEmpty()) {
			throw new CheckedException("生成点巡检明细需要已保存的原任务、任务编号及检项");
		}
		for (TpmCheckTaskDetailsEntity detail : snapshots) {
			detail.setTaskId(task.getId());
			detail.setTaskCode(task.getTaskCode());
		}
		if (!saveBatch(snapshots)) {
			throw new CheckedException("点巡检任务明细保存失败");
		}
	}

	@Override
	public List<TpmCheckTaskDetailsEntity> forTask(Long taskId) {
		if (taskId == null) {
			throw new CheckedException("此历史记录尚未关联原点巡检任务，请核对原单");
		}
		var snapshots = list(new LambdaQueryWrapper<TpmCheckTaskDetailsEntity>()
				.eq(TpmCheckTaskDetailsEntity::getTaskId, taskId)
				.orderByAsc(TpmCheckTaskDetailsEntity::getId));
		if (snapshots.isEmpty()) {
			throw new CheckedException("点巡检任务 " + taskId + " 缺少已确认归属的检项，请核对原始明细");
		}
		return snapshots;
	}
}
