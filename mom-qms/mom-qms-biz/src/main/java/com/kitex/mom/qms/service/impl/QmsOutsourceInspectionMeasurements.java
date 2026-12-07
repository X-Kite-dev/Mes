package com.kitex.mom.qms.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.kitex.mom.qms.dto.inspection.InspectionCheckResultBatchParam;
import com.kitex.mom.qms.dto.inspection.InspectionCheckResultParam;
import com.kitex.mom.qms.dto.inspection.InspectionItemResultRecord;
import com.kitex.mom.qms.entity.QmsInspectionPurchaseItemResultRecordEntity;
import com.kitex.mom.qms.entity.QmsInspectionPurchaseTaskDetailEntity;
import com.kitex.mom.qms.entity.QmsInspectionPurchaseTaskEntity;
import com.kitex.mom.qms.entity.QmsQualityStandardItemEntity;
import com.kitex.mom.qms.enums.CheckTypeEnum;
import com.kitex.mom.qms.enums.InspectionTaskResultEnum;
import com.kitex.mom.qms.enums.InspectionTaskStatusEnum;
import com.kitex.mom.qms.mapper.QmsInspectionPurchaseTaskMapper;
import com.kitex.mom.qms.mapper.QmsOutsourceInspectionStore;
import com.kitex.mom.qms.mapper.QmsOutsourceInspectionStore.Binding;
import com.kitex.mom.qms.service.InspectionPurchaseHistoryService;
import com.kitex.mom.qms.service.InspectionPurchaseItemResultRecordService;
import com.kitex.mom.qms.service.QmsInspectionPurchaseTaskDetailService;
import com.kitex.mom.qms.service.QualityStandardItemService;
import com.kitex.mom.qms.service.impl.QmsOutsourceInspectionAccess.Actor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.kitex.mom.qms.service.impl.QmsOutsourceInspectionAccess.require;

/** 沿既定样本计划保存委外测量，并在原来料事务中签发精确实收流水的永久结果。 */
@Service
@RequiredArgsConstructor
public class QmsOutsourceInspectionMeasurements {

	private final QmsOutsourceInspectionAccess access;
	private final QmsOutsourceInspectionStore store;
	private final QmsInspectionPurchaseTaskMapper tasks;
	private final QmsInspectionPurchaseTaskDetailService details;
	private final InspectionPurchaseItemResultRecordService samples;
	private final QualityStandardItemService standards;
	private final InspectionPurchaseHistoryService history;

	/** 原来料单条暂存事务内保存当前明细的一次实际测量。 */
	boolean saveIfOutsource(Long taskId, InspectionCheckResultParam input) {
		if (!store.containsTask(taskId)) {
			return false;
		}
		save(taskId, List.of(input), null, false);
		return true;
	}

	/** 原来料批量事务内暂存，具备上报权限的人在完成全部项目后可同时签发。 */
	boolean saveIfOutsource(InspectionCheckResultBatchParam input) {
		if (!store.containsTask(input.getTaskId())) {
			return false;
		}
		save(input.getTaskId(), input.getResults(), input.getAnnex(), true);
		return true;
	}

	/** 原来料上报事务内签发，同一任务已经签发时保留第一次结论和签名。 */
	boolean submitIfOutsource(Long taskId) {
		if (!store.containsTask(taskId)) {
			return false;
		}
		require(access.canSign(), "当前人员没有来料检验上报权限");
		Actor actor = access.requireFactory(true);
		store.requireReady();
		Binding binding = access.lockTask(actor, taskId);
		if (binding.decision() == null) {
			var task = nativeTask(binding);
			requireRunning(task);
			finish(task, taskDetails(binding).values(), binding, actor);
		}
		return true;
	}

	/**
	 * 持绑定行锁处理同一任务的所有明细增量，批内同一明细可能有多次测量。
	 * 一个样本失败即由调用方事务回滚整批；只从请求读取与测量有关的值。
	 */
	private void save(Long taskId, List<InspectionCheckResultParam> input, String annex, boolean autoSubmit) {
		require(input != null && !input.isEmpty(), "请填写实际检验结果");
		Actor actor = access.requireSampling();
		store.requireReady();
		Binding binding = access.lockTask(actor, taskId);
		require(binding.decision() == null, "该委外实收质检已签发，请回读原任务结果");
		var task = nativeTask(binding);
		requireRunning(task);
		var items = taskDetails(binding);

		var records = new ArrayList<QmsInspectionPurchaseItemResultRecordEntity>();
		var changed = new LinkedHashMap<Long, QmsInspectionPurchaseTaskDetailEntity>();
		Date measuredAt = new Date();
		for (var measurement : input) {
			require(measurement != null && measurement.getDetailId() != null,
					"请选择原任务的检验项并填写测量");
			var detail = items.get(measurement.getDetailId());
			require(detail != null, "检测项不属于当前委外来料质检任务");
			// 网络重试或多人先后录入时，沿锁内实际进度拒绝再次占用另一个待检样本。
			require(measurement.getExpectedFinishNum() != null
							&& Objects.equals(measurement.getExpectedFinishNum(), detail.getFinishNum()),
					"样本进度已变化，请刷新原任务核对实测记录");
			var sample = measure(detail, measurement.getRecord(), measuredAt);
			records.add(sample);
			changed.put(detail.getId(), detail);
		}

		require(samples.saveBatch(records), "委外来料测量保存失败");
		require(details.updateBatchById(changed.values()), "委外来料样本进度保存失败");
		boolean annexChanged = annex != null && !annex.isBlank();
		if (annexChanged) {
			task.setAnnex(annex);
		}
		if (InspectionTaskStatusEnum.WAIT.name().equals(task.getStatus()) || annexChanged) {
			task.setStatus(InspectionTaskStatusEnum.RUNNING.name());
			require(tasks.updateById(task) == 1, "委外来料任务状态保存失败");
		}
		if (autoSubmit && access.canSign() && items.values().stream().allMatch(item -> item.getWaitNum() == 0)) {
			finish(task, items.values(), binding, actor);
		}
	}

	/** 用冻结明细判单次测量，再按冻结 AC 计算该项进度。 */
	private QmsInspectionPurchaseItemResultRecordEntity measure(QmsInspectionPurchaseTaskDetailEntity detail,
			InspectionItemResultRecord input, Date measuredAt) {
		require(input != null
						&& (input.getTaskId() == null || Objects.equals(input.getTaskId(), detail.getTaskId()))
						&& (input.getDetailId() == null || Objects.equals(input.getDetailId(), detail.getId())),
				"样本未填写或不属于本次检测项");
		require(detail.getWaitNum() != null && detail.getWaitNum() > 0
						&& detail.getFinishNum() != null && detail.getFinishNum() >= 0
						&& detail.getUnqualifiedNum() != null && detail.getUnqualifiedNum() >= 0
						&& detail.getUnqualifiedNum() <= detail.getFinishNum()
						&& detail.getTotalNum() != null
						&& (long) detail.getFinishNum() + detail.getWaitNum() == detail.getTotalNum(),
				"检测项没有待检样本或样本记录不一致，请刷新原任务");
		boolean passed = assess(detail, input);
		detail.setFinishNum(detail.getFinishNum() + 1);
		detail.setWaitNum(detail.getWaitNum() - 1);
		if (!passed) {
			detail.setUnqualifiedNum(detail.getUnqualifiedNum() + 1);
		}
		detail.setQualifiedStatus(detail.getUnqualifiedNum() <= acceptance(detail));
		Double value = CheckTypeEnum.BOOL.name().equals(detail.getCheckType()) ? null : input.getDoubleValue();
		return new QmsInspectionPurchaseItemResultRecordEntity().setTaskId(detail.getTaskId())
				.setDetailId(detail.getId()).setDetailName(detail.getName()).setTime(measuredAt)
				.setDoubleValue(value).setQualified(passed);
	}

	/**
	 * 复用来料判定算法，使用创建任务时已冻结的类型和限值。标准后来修改、停用或删除不改变这笔原件。
	 */
	private boolean assess(QmsInspectionPurchaseTaskDetailEntity detail, InspectionItemResultRecord input) {
		if (CheckTypeEnum.BOOL.name().equals(detail.getCheckType())) {
			require(input.getQualified() != null, detail.getName() + "须填写实际合格或不合格");
		} else {
			require(input.getDoubleValue() != null && Double.isFinite(input.getDoubleValue()),
					detail.getName() + "须填写有效测量值");
		}
		var frozen = new QmsQualityStandardItemEntity().setCheckType(detail.getCheckType())
				.setLowerLimit(detail.getLowerLimit()).setUpperLimit(detail.getUpperLimit());
		Boolean result = standards.judgementCheckResult(input, frozen);
		require(result != null, detail.getName() + "缺少可判定测量");
		return result;
	}

	/**
	 * 验实每项已落库的测量、冻结允收阈值及签名。委外实收依源证明回读，保持原库存隔离权属。
	 */
	private void finish(QmsInspectionPurchaseTaskEntity task,
			Iterable<QmsInspectionPurchaseTaskDetailEntity> items, Binding binding, Actor actor) {
		var recorded = samples.lambdaQuery().eq(QmsInspectionPurchaseItemResultRecordEntity::getTaskId, task.getId())
				.list().stream().collect(Collectors.groupingBy(QmsInspectionPurchaseItemResultRecordEntity::getDetailId));
		boolean qualified = true;
		for (var detail : items) {
			var records = recorded.remove(detail.getId());
			require(detail.getTotalNum() != null && detail.getTotalNum() > 0 && Objects.equals(detail.getWaitNum(), 0)
							&& Objects.equals(detail.getFinishNum(), detail.getTotalNum())
							&& records != null && records.size() == detail.getTotalNum(),
					detail.getName() + "仍缺实际检验样本或记录数与样本计划不一致");
			int rejected = 0;
			for (var sample : records) {
				var input = new InspectionItemResultRecord().setDoubleValue(sample.getDoubleValue())
						.setQualified(sample.getQualified());
				boolean passed = assess(detail, input);
				require(sample.getTime() != null && Objects.equals(sample.getQualified(), passed),
						"委外实收实际测量与冻结判定不一致");
				if (!passed) {
					rejected++;
				}
			}
			boolean itemQualified = rejected <= acceptance(detail);
			require(Objects.equals(detail.getUnqualifiedNum(), rejected)
							&& Objects.equals(detail.getQualifiedStatus(), itemQualified),
					"委外实收实际样本与检测项汇总不一致");
			qualified &= itemQualified;
		}
		require(recorded.isEmpty(), "委外实收任务含不属于本样本计划的测量");

		task.setResult(qualified ? InspectionTaskResultEnum.QUALIFIED.name() : InspectionTaskResultEnum.UN_QUALIFIED.name())
				.setStatus(InspectionTaskStatusEnum.FINISHED.name()).setLatestInspectionTime(new Date());
		require(tasks.updateById(task) == 1, "委外实收原来料任务终判保存失败");
		history.check(task);
		store.decide(binding, qualified ? "QUALIFIED" : "REJECTED", actor.username());
	}

	private QmsInspectionPurchaseTaskEntity nativeTask(Binding source) {
		var task = tasks.selectOne(Wrappers.<QmsInspectionPurchaseTaskEntity>lambdaQuery()
				.eq(QmsInspectionPurchaseTaskEntity::getId, source.taskId())
				.eq(QmsInspectionPurchaseTaskEntity::getTenantId, source.tenantId())
				.eq(QmsInspectionPurchaseTaskEntity::getFactoryCode, source.factoryCode()));
		require(task != null && Objects.equals(task.getNum(), source.samplePopulation()),
				"委外实收缺少可核验的原来料任务");
		return task;
	}

	private Map<Long, QmsInspectionPurchaseTaskDetailEntity> taskDetails(Binding source) {
		var list = details.lambdaQuery().eq(QmsInspectionPurchaseTaskDetailEntity::getTaskId, source.taskId())
				.eq(QmsInspectionPurchaseTaskDetailEntity::getTenantId, source.tenantId())
				.eq(QmsInspectionPurchaseTaskDetailEntity::getFactoryCode, source.factoryCode()).list();
		require(!list.isEmpty(), "委外实收任务没有已冻结的检测项");
		return list.stream().collect(Collectors.toMap(QmsInspectionPurchaseTaskDetailEntity::getId, detail -> detail));
	}

	private static int acceptance(QmsInspectionPurchaseTaskDetailEntity detail) {
		return Objects.requireNonNullElse(detail.getAc(), 0);
	}

	private static void requireRunning(QmsInspectionPurchaseTaskEntity task) {
		require(task.getResult() == null && (InspectionTaskStatusEnum.WAIT.name().equals(task.getStatus())
						|| InspectionTaskStatusEnum.RUNNING.name().equals(task.getStatus())),
				"原来料质检任务状态不允许填写或签发");
	}
}
