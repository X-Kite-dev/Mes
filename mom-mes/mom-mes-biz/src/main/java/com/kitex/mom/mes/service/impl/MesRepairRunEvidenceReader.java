package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesRepairAgentReleaseEvidence;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesRepairArrangeStop;
import com.kitex.mom.mes.entity.MesRepairProductionRelease;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesRepairArrangeStopMapper;
import com.kitex.mom.mes.mapper.MesRepairProductionReleaseMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskExecutionSegmentMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 回核无直接计划号派工的原始维修复工加工段。只读取 MES 原账，沿用开工门禁与停工履历的组织范围。
 */
@Component
@RequiredArgsConstructor
class MesRepairRunEvidenceReader {

	private final MesTaskArrangeMapper arranges;
	private final MesTaskMapper tasks;
	private final MesProduceTaskMapper operations;
	private final MesRepairArrangeStopMapper stops;
	private final MesTaskExecutionSegmentMapper segments;
	private final MesRepairProductionReleaseMapper releases;

	/**
	 * 调用方已核实际工厂读权限，在同一只读快照中确认本停工无发件后调用。
	 * 只有首段、窗口和生效批准均可核验时才填复工字段；冲突则由调用方记录待核原因。
	 */
	void populate(MesRepairArrangeStop stop, MesRepairAgentReleaseEvidence.Stop item) {
		var arrange = arranges.selectOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, stop.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, stop.getFactoryCode())
				.eq(MesTaskArrangeEntity::getId, stop.getArrangeId())
				.eq(MesTaskArrangeEntity::getCode, stop.getArrangeCode()));
		require(arrange != null && StrUtil.isNotBlank(arrange.getTaskCode()), "无法核对原派工及工单");
		var orders = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.select(MesTaskEntity::getId, MesTaskEntity::getPlanNo)
				.eq(MesTaskEntity::getTenantId, stop.getTenantId())
				.eq(MesTaskEntity::getFactoryCode, stop.getFactoryCode())
				.eq(MesTaskEntity::getCode, arrange.getTaskCode())
				.last("LIMIT 2"));
		require(orders.size() == 1, "无法唯一核对原工单的直接计划来源");
		boolean directPlan = StrUtil.isNotBlank(orders.get(0).getPlanNo());
		item.setPlanReceiptApplicable(directPlan);
		if (directPlan) {
			// 历史派工已运行但缺发件时，保留计划来源并提醒核对原凭证。
			boolean runAfterStop = stop.getStopTime() != null && segments.exists(runs(stop)
					.ge(MesTaskExecutionSegmentEntity::getStartTime, stop.getStopTime())
					.in(MesTaskExecutionSegmentEntity::getStatus, "OPEN", "CLOSED")
					.and(query -> query.isNull(MesTaskExecutionSegmentEntity::getCloseReason)
							.or().ne(MesTaskExecutionSegmentEntity::getCloseReason, "LEGACY_GAP")));
			require(!"PRODUCT".equals(arrange.getStatus()) && !runAfterStop,
					"派工已运行或存在停工后加工段，本次复工发件凭证待核");
			return;
		}

		assertOperation(arrange);
		require(stop.getStopTime() != null && StrUtil.isNotBlank(stop.getDeviceCode()), "原维修停工时间或设备缺失");
		var stoppedRun = stoppedRun(stop, arrange);
		var next = nextStop(stop);
		var first = firstRun(stop, arrange, stoppedRun, next);
		if (first == null) {
			require(next == null && !"PRODUCT".equals(arrange.getStatus()),
					"派工已运行或有后续维修停工，但缺少本次实际加工段");
			return;
		}
		var approval = approvalAt(stop, arrange, first.getStartTime());
		String fingerprint = MesRepairResumeEventService.hash(JSONUtil.toJsonStr(List.of(
				"MES_REPAIR_RUN_V1", stop.getTenantId(), stop.getFactoryCode(), stop.getId(), stop.getRepairTaskId(),
				stop.getStopTime().toString(), arrange.getId(), arrange.getCode(), orders.get(0).getId(),
				arrange.getTaskCode(), arrange.getProduceTaskCode(), arrange.getRouteCode(), stop.getDeviceCode(),
				approval.getId(), approval.getEvidenceFingerprint(), first.getId(), first.getStartTime().toString())));
		item.setResumeProofSource("MES_RUN_SEGMENT")
				.setResumeSegmentId(first.getId().toString())
				.setResumeReleaseId(approval.getId().toString())
				.setResumeSourceFingerprint(fingerprint)
				.setResumedAt(first.getStartTime());
	}

	/** 使用原实际工序任务编码，校验冻结派工归属及执行协议。 */
	private void assertOperation(MesTaskArrangeEntity arrange) {
		require(StrUtil.isNotBlank(arrange.getProduceTaskCode()) && StrUtil.isNotBlank(arrange.getRouteCode()),
				"原派工缺少实际工序任务或工序");
		var matches = operations.selectList(new LambdaQueryWrapper<MesProduceTaskEntity>()
				.eq(MesProduceTaskEntity::getTenantId, arrange.getTenantId())
				.eq(MesProduceTaskEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesProduceTaskEntity::getTaskCode, arrange.getTaskCode())
				.eq(MesProduceTaskEntity::getCode, arrange.getProduceTaskCode())
				.last("LIMIT 2"));
		require(matches.size() == 1, "无法唯一核对原实际工序任务");
		MesFrozenExecutionGraph.assertArrangement(matches.get(0), arrange);
	}

	/**
	 * 有停机段必须核回本次维修截断的原段。历史无开段标记仅用于确定停工时刻，不能作为实际开工证据。
	 */
	private MesTaskExecutionSegmentEntity stoppedRun(MesRepairArrangeStop stop, MesTaskArrangeEntity arrange) {
		if ("LEGACY_NO_OPEN".equals(stop.getSegmentMode()) && stop.getSegmentId() == null) {
			require(!segments.exists(runs(stop)
					.lt(MesTaskExecutionSegmentEntity::getStartTime, stop.getStopTime())
					.and(q -> q.isNull(MesTaskExecutionSegmentEntity::getEndTime)
							.or().gt(MesTaskExecutionSegmentEntity::getEndTime, stop.getStopTime()))
					.and(q -> q.isNull(MesTaskExecutionSegmentEntity::getCloseReason)
							.or().ne(MesTaskExecutionSegmentEntity::getCloseReason, "LEGACY_GAP"))),
					"历史停工缺少原截断段，且存在跨越停工时刻的加工段");
			return null;
		}
		require("CLOSED_OPEN".equals(stop.getSegmentMode()) && stop.getSegmentId() != null,
				"原维修停工加工段边界缺失");
		var segment = segments.selectOne(runs(stop).eq(MesTaskExecutionSegmentEntity::getId, stop.getSegmentId()));
		require(matchesExecution(segment, arrange, stop) && "CLOSED".equals(segment.getStatus())
						&& "REPAIR_STOP".equals(segment.getCloseReason())
						&& segment.getStartTime().isBefore(stop.getStopTime())
						&& stop.getStopTime().equals(segment.getEndTime()),
				"原维修停工加工段的归属或时刻不一致");
		return segment;
	}

	/** 与开工门一样按停工主键确定先后；相同或反序时刻不能划定历史窗口。 */
	private MesRepairArrangeStop nextStop(MesRepairArrangeStop stop) {
		require(!stops.exists(stopHistory(stop).and(q -> q.lt(MesRepairArrangeStop::getId, stop.getId())
						.ge(MesRepairArrangeStop::getStopTime, stop.getStopTime())
						.or(later -> later.gt(MesRepairArrangeStop::getId, stop.getId())
								.le(MesRepairArrangeStop::getStopTime, stop.getStopTime())))),
				"同一派工的维修停工时刻重复或顺序不一致");
		var next = stops.selectOne(stopHistory(stop).gt(MesRepairArrangeStop::getId, stop.getId())
				.orderByAsc(MesRepairArrangeStop::getId).last("LIMIT 1"));
		require(next == null || next.getStopTime() != null && Objects.equals(next.getArrangeCode(), stop.getArrangeCode()),
				"后续维修停工边界无法核对");
		return next;
	}

	/**
	 * 先按派工查原始首段，再校验工单、实际工序和设备。若首段有冲突，不能略过它取之后的普通复工。
	 */
	private MesTaskExecutionSegmentEntity firstRun(MesRepairArrangeStop stop, MesTaskArrangeEntity arrange,
												  MesTaskExecutionSegmentEntity stopped, MesRepairArrangeStop next) {
		var candidates = segments.selectList(runs(stop)
				.ge(MesTaskExecutionSegmentEntity::getStartTime, stop.getStopTime())
				.le(next != null, MesTaskExecutionSegmentEntity::getStartTime, next == null ? null : next.getStopTime())
				.orderByAsc(MesTaskExecutionSegmentEntity::getStartTime, MesTaskExecutionSegmentEntity::getId)
				.last("LIMIT 2"));
		if (candidates.isEmpty()) {
			return null;
		}
		var first = candidates.get(0);
		var second = candidates.size() == 2 ? candidates.get(1) : null;
		require(matchesExecution(first, arrange, stop)
						&& first.getStartTime().isAfter(stop.getStopTime())
						&& (next == null || first.getStartTime().isBefore(next.getStopTime()))
						&& continuesStoppedRun(stop, stopped, first),
				"维修停工后的首个加工段归属、开始时刻或段序不一致");
		if ("OPEN".equals(first.getStatus())) {
			require(next == null && second == null && first.getEndTime() == null && first.getCloseReason() == null,
					"首个未关闭加工段与后续开工或停工重复");
			return first;
		}
		require("CLOSED".equals(first.getStatus()) && StrUtil.isNotBlank(first.getCloseReason())
						&& !"LEGACY_GAP".equals(first.getCloseReason())
						&& first.getEndTime() != null && first.getEndTime().isAfter(first.getStartTime())
						&& (next == null || !first.getEndTime().isAfter(next.getStopTime()))
						&& (second == null || !first.getEndTime().isAfter(second.getStartTime()))
						&& (!"REPAIR_STOP".equals(first.getCloseReason()) || next != null
								&& "CLOSED_OPEN".equals(next.getSegmentMode())
								&& Objects.equals(first.getId(), next.getSegmentId())
								&& Objects.equals(first.getDeviceCode(), next.getDeviceCode())
								&& first.getEndTime().equals(next.getStopTime())),
				"首个加工段为撤销、历史补段或与其他加工和维修边界冲突");
		return first;
	}

	/** 有原停机段时不能跨过缺失或顺序异常的 RUN；已存在的非加工段允许占用中间段号。 */
	private boolean continuesStoppedRun(MesRepairArrangeStop stop, MesTaskExecutionSegmentEntity stopped,
										MesTaskExecutionSegmentEntity first) {
		if (stopped == null) {
			return true;
		}
		int intervening = first.getSegmentNo() - stopped.getSegmentNo() - 1;
		if (intervening <= 0) {
			return intervening == 0;
		}
		return segments.selectCount(executionHistory(stop)
				.gt(MesTaskExecutionSegmentEntity::getSegmentNo, stopped.getSegmentNo())
				.lt(MesTaskExecutionSegmentEntity::getSegmentNo, first.getSegmentNo())
				.in(MesTaskExecutionSegmentEntity::getSegmentType, "SETUP", "DISASSEMBLY")) == intervening;
	}

	/** 按原开工门的决策主键顺序回溯，排除开工同刻及开工后发生的决策。 */
	private MesRepairProductionRelease approvalAt(MesRepairArrangeStop stop, MesTaskArrangeEntity arrange,
												  LocalDateTime startedAt) {
		var latest = releases.selectOne(releaseHistory(stop).le(MesRepairProductionRelease::getOperationTime, startedAt)
				.orderByDesc(MesRepairProductionRelease::getId).last("LIMIT 1"));
		require(latest != null && "APPROVE".equals(latest.getAction())
						&& Objects.equals(latest.getArrangeId(), arrange.getId())
						&& latest.getOperationTime().isAfter(stop.getStopTime())
						&& latest.getOperationTime().isBefore(startedAt)
						&& !releases.exists(releaseHistory(stop).lt(MesRepairProductionRelease::getId, latest.getId())
								.ge(MesRepairProductionRelease::getOperationTime, latest.getOperationTime())),
				"首个加工段开始前缺少时间及归属一致的有效复产批准");
		var evidence = JSONUtil.parseObj(latest.getEvidenceJson());
		Long receiptId = evidence.getLong("recoveryReceiptId");
		require("MES_REPAIR_PRODUCTION_RELEASE_V1".equals(evidence.getStr("version"))
						&& Objects.equals(evidence.getLong("tenantId"), stop.getTenantId())
						&& Objects.equals(evidence.getStr("factoryCode"), stop.getFactoryCode())
						&& Objects.equals(evidence.getLong("stopId"), stop.getId())
						&& Objects.equals(evidence.getLong("repairTaskId"), stop.getRepairTaskId())
						&& Objects.equals(evidence.getLong("arrangeId"), arrange.getId())
						&& Objects.equals(evidence.getStr("arrangeCode"), arrange.getCode())
						&& Objects.equals(evidence.getStr("taskCode"), arrange.getTaskCode())
						&& Objects.equals(evidence.getStr("produceTaskCode"), arrange.getProduceTaskCode())
						&& Objects.equals(evidence.getStr("plannedDeviceCode"), stop.getDeviceCode())
						&& receiptId != null && receiptId > 0
						&& Objects.equals(latest.getEvidenceFingerprint(), MesRepairResumeEventService.hash(latest.getEvidenceJson())),
				"原复产批准冻结的停工、工单、工序、设备或恢复回执无法核对");
		return latest;
	}

	private LambdaQueryWrapper<MesRepairArrangeStop> stopHistory(MesRepairArrangeStop stop) {
		return new LambdaQueryWrapper<MesRepairArrangeStop>()
				.eq(MesRepairArrangeStop::getTenantId, stop.getTenantId())
				.eq(MesRepairArrangeStop::getFactoryCode, stop.getFactoryCode())
				.eq(MesRepairArrangeStop::getArrangeId, stop.getArrangeId());
	}

	private LambdaQueryWrapper<MesRepairProductionRelease> releaseHistory(MesRepairArrangeStop stop) {
		return new LambdaQueryWrapper<MesRepairProductionRelease>()
				.eq(MesRepairProductionRelease::getTenantId, stop.getTenantId())
				.eq(MesRepairProductionRelease::getFactoryCode, stop.getFactoryCode())
				.eq(MesRepairProductionRelease::getStopId, stop.getId());
	}

	private LambdaQueryWrapper<MesTaskExecutionSegmentEntity> runs(MesRepairArrangeStop stop) {
		return executionHistory(stop).eq(MesTaskExecutionSegmentEntity::getSegmentType, "RUN");
	}

	private LambdaQueryWrapper<MesTaskExecutionSegmentEntity> executionHistory(MesRepairArrangeStop stop) {
		return new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
				.eq(MesTaskExecutionSegmentEntity::getTenantId, stop.getTenantId())
				.eq(MesTaskExecutionSegmentEntity::getFactoryCode, stop.getFactoryCode())
				.eq(MesTaskExecutionSegmentEntity::getArrangeId, stop.getArrangeId());
	}

	private boolean matchesExecution(MesTaskExecutionSegmentEntity segment, MesTaskArrangeEntity arrange,
									 MesRepairArrangeStop stop) {
		return segment != null && segment.getId() != null && segment.getId() > 0 && segment.getStartTime() != null
				&& segment.getSegmentNo() != null && segment.getSegmentNo() > 0
				&& Objects.equals(segment.getArrangeCode(), arrange.getCode())
				&& Objects.equals(segment.getTaskCode(), arrange.getTaskCode())
				&& Objects.equals(segment.getProduceTaskCode(), arrange.getProduceTaskCode())
				&& Objects.equals(segment.getProcessCode(), arrange.getRouteCode())
				&& Objects.equals(segment.getDeviceCode(), stop.getDeviceCode());
	}

	private static void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
