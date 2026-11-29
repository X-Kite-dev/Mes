package com.kitex.mom.tpm.task;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantBroker;
import com.kitex.mom.common.seq.api.feign.RemoteSeqConfigService;
import com.kitex.mom.tpm.entity.TpmCheckPlanEntity;
import com.kitex.mom.tpm.entity.TpmCheckTaskDetailsEntity;
import com.kitex.mom.tpm.entity.TpmCheckTaskEntity;
import com.kitex.mom.tpm.enums.CheckTaskSourceEnum;
import com.kitex.mom.tpm.enums.CheckTaskStateEnum;
import com.kitex.mom.tpm.enums.CheckTypeEnum;
import com.kitex.mom.tpm.enums.PlanExecuteStateEnum;
import com.kitex.mom.tpm.enums.TimeUnitEnum;
import com.kitex.mom.tpm.mapper.TpmDeviceItemMapper;
import com.kitex.mom.tpm.service.TpmCheckPlanService;
import com.kitex.mom.tpm.service.TpmCheckTaskDetailsService;
import com.kitex.mom.tpm.service.TpmCheckTaskService;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** 从到期计划生成点巡检任务，标准来自原计划所属工厂的项目绑定。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TpmCheckPlanTask {

	private final TpmDeviceItemMapper deviceItems;
	private final TpmCheckPlanService plans;
	private final TpmCheckTaskService tasks;
	private final TpmCheckTaskDetailsService details;
	private final RemoteSeqConfigService numbers;
	private final TransactionTemplate transactions;

	/** 按分钟检查启用计划；一张计划写入失败不回滚其他工厂已生成的任务。 */
	@XxlJob("device_check")
	public void deviceCheck() {
		LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
		List<TpmCheckPlanEntity> candidates = plans.list(activePlans(now).orderByAsc(TpmCheckPlanEntity::getId));
		int failures = 0;
		for (TpmCheckPlanEntity plan : candidates) {
			if (!due(plan, now)) {
				continue;
			}
			try {
				inPlanOrganization(plan, now);
			} catch (RuntimeException failure) {
				failures++;
				log.error("生成点巡检任务失败，计划 {}，工厂 {}", plan.getId(), plan.getFactoryCode(), failure);
			}
		}
		if (failures > 0) {
			throw new CheckedException("有 " + failures + " 张点巡检计划生成任务失败，请核对计划及调用回执");
		}
	}

	/** 工作线程从计划恢复组织，使取号、主表写入与检项查询使用同一来源。 */
	private void inPlanOrganization(TpmCheckPlanEntity plan, LocalDateTime now) {
		String previousFactory = FactoryContextHolder.getFactoryCode();
		try {
			FactoryContextHolder.setFactoryCode(plan.getFactoryCode());
			TenantBroker.runAs(plan.getTenantId(), tenant ->
					transactions.executeWithoutResult(status -> generate(plan, now)));
		} finally {
			FactoryContextHolder.setFactoryCode(previousFactory);
		}
	}

	private LambdaQueryWrapper<TpmCheckPlanEntity> activePlans(LocalDateTime now) {
		return new LambdaQueryWrapper<TpmCheckPlanEntity>()
				.eq(TpmCheckPlanEntity::getExecuteState, PlanExecuteStateEnum.ING.getCode())
				.le(TpmCheckPlanEntity::getPlanStart, now)
				.ge(TpmCheckPlanEntity::getPlanEnd, now);
	}

	/** 保留原计划的分钟、小时及天周期。同一分钟已经生成的不再执行。 */
	private boolean due(TpmCheckPlanEntity plan, LocalDateTime now) {
		if (plan.getTenantId() == null || plan.getTenantId() <= 0 || StrUtil.isBlank(plan.getFactoryCode())
				|| StrUtil.isBlank(plan.getDeviceCode()) || CheckTypeEnum.getNameByCode(plan.getType()) == null
				|| plan.getCircleTime() == null || plan.getCircleTime() <= 0 || plan.getPlanStart() == null
				|| TimeUnitEnum.getNameByCode(plan.getCircleTimeUnit()) == null) {
			log.warn("点巡检计划 {} 的组织、设备、类型或周期不完整，未生成任务", plan.getId());
			return false;
		}
		LocalDateTime anchor = plan.getLastTime() == null ? plan.getPlanStart() : plan.getLastTime();
		long elapsed = ChronoUnit.MINUTES.between(anchor.truncatedTo(ChronoUnit.MINUTES), now);
		long period = plan.getCircleTime();
		if (TimeUnitEnum.DAY.getCode().equals(plan.getCircleTimeUnit())) {
			period *= 1440;
		} else if (TimeUnitEnum.HOUR.getCode().equals(plan.getCircleTimeUnit())) {
			period *= 60;
		}
		return elapsed >= 0 && (plan.getLastTime() == null || elapsed > 0) && elapsed % period == 0;
	}

	/** 锁原计划后再核组织和周期。任务、标准快照及执行时间在同一事务提交。 */
	private void generate(TpmCheckPlanEntity candidate, LocalDateTime now) {
		TpmCheckPlanEntity plan = plans.getOne(activePlans(now)
				.eq(TpmCheckPlanEntity::getId, candidate.getId())
				.eq(TpmCheckPlanEntity::getTenantId, candidate.getTenantId())
				.eq(TpmCheckPlanEntity::getFactoryCode, candidate.getFactoryCode()).last("FOR UPDATE"));
		if (plan == null || !due(plan, now)) {
			return;
		}
		var bindings = deviceItems.forDevice(plan.getTenantId(), plan.getFactoryCode(), plan.getDeviceCode(), plan.getType());
		if (bindings.isEmpty()) {
			throw new CheckedException("设备在计划所属工厂未维护对应检项");
		}
		var receipt = numbers.create("device_check_task");
		if (receipt == null || !receipt.isOk() || StrUtil.isBlank(receipt.getData())) {
			throw new CheckedException("未取得点巡检任务编号");
		}
		String taskCode = receipt.getData();
		TpmCheckTaskEntity task = new TpmCheckTaskEntity();
		BeanUtils.copyProperties(plan, task, "id");
		task.setTaskCode(taskCode);
		task.setPlanId(plan.getId());
		task.setPlanName(plan.getName());
		task.setState(CheckTaskStateEnum.ASSIGNED.getCode());
		task.setSource(CheckTaskSourceEnum.PLAN.getCode());

		List<TpmCheckTaskDetailsEntity> snapshots = new ArrayList<>();
		for (var binding : bindings) {
			TpmCheckTaskDetailsEntity detail = new TpmCheckTaskDetailsEntity();
			BeanUtils.copyProperties(binding, detail, "id");
			detail.setItemCode(binding.getCode());
			detail.setItemName(binding.getName());
			snapshots.add(detail);
		}
		if (!tasks.save(task)) {
			throw new CheckedException("点巡检计划生成任务失败");
		}
		details.saveForTask(task, snapshots);
		if (!plans.update(new LambdaUpdateWrapper<TpmCheckPlanEntity>()
				.eq(TpmCheckPlanEntity::getId, plan.getId())
				.eq(TpmCheckPlanEntity::getTenantId, plan.getTenantId())
				.eq(TpmCheckPlanEntity::getFactoryCode, plan.getFactoryCode())
				.set(TpmCheckPlanEntity::getLastTime, now))) {
			throw new CheckedException("点巡检任务、明细及计划执行时间未同时保存");
		}
	}
}
