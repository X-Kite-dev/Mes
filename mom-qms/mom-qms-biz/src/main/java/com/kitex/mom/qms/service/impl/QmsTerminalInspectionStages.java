package com.kitex.mom.qms.service.impl;

import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.InspectionStage;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.InspectionStageTask;
import com.kitex.mom.qms.mapper.QmsTerminalQualityStageMapper.Fact;
import com.kitex.mom.qms.mapper.QmsTerminalQualityVerdictMapper.Verdict;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 汇集原报工的各阶段原账，以唯一实际放行回执核定已证实的整笔终局。 */
final class QmsTerminalInspectionStages {

	private static final List<String> STAGES = List.of("FIRST", "MIDDLE", "LAST");
	private static final List<String> INCOMPLETE_STATES = List.of("UNVERIFIED", "CANCELED", "PENDING_RESULT", "PENDING_APPLICATION");

	private QmsTerminalInspectionStages() {
	}

	/**
	 * 按冻结阶段和实际报工主键返回当前阶段信息。
	 *
	 * @param facts 同一快照已核组织及末序范围的查询结果
	 * @param showHistory 当前岗位是否具有正式检验原事件查看权限
	 * @return 未能读取阶段的原单不在结果内；明确免检的原单值为空数组
	 */
	static Map<String, List<InspectionStage>> summarize(List<Fact> facts, boolean showHistory) {
		Map<String, List<Fact>> byReport = facts.stream().collect(Collectors.groupingBy(Fact::reportId));
		var result = new LinkedHashMap<String, List<InspectionStage>>();
		for (var entry : byReport.entrySet()) {
			List<Fact> report = entry.getValue();
			if (report.size() == 1 && report.get(0).stage() == null && report.get(0).taskId() == null) {
				result.put(entry.getKey(), List.of());
				continue;
			}
			if (report.stream().anyMatch(fact -> !STAGES.contains(Objects.toString(fact.stage(), "")))) {
				continue;
			}
			Map<String, List<Fact>> phases = report.stream().collect(Collectors.groupingBy(Fact::stage));
			var stages = new ArrayList<InspectionStage>(phases.size());
			for (String phase : STAGES) {
				if (phases.containsKey(phase)) {
					stages.add(summarizeStage(phase, phases.get(phase), showHistory));
				}
			}
			result.put(entry.getKey(), List.copyOf(stages));
		}
		return Map.copyOf(result);
	}

	/**
	 * 只将实际放行事件对应的原量返回给终局汇总。相同报工有多条候选时保持待核。
	 * @param facts 同一快照已核组织、末序及全量阶段证据的结果
	 * @param unit 本工单末序冻结的生产基本单位
	 * @return 具备唯一有效放行回执的整量终局，按原报工主键索引
	 */
	static Map<String, Verdict> verifiedWholeVerdicts(List<Fact> facts, String unit) {
		Map<String, List<Fact>> byReport = facts.stream().filter(fact -> fact.wholeReleased() != null)
					.collect(Collectors.groupingBy(Fact::reportId));
		var verdicts = new LinkedHashMap<String, Verdict>();
		for (var entry : byReport.entrySet()) {
			var matches = entry.getValue();
			if (matches.size() != 1) {
				continue;
			}
			Fact release = matches.get(0);
			if (release.wholeReleased().signum() > 0 && "APPLIED".equals(release.state()) && "RESULT".equals(release.eventType())
						&& release.taskId() != null && release.eventId() != null && release.applicationId() != null) {
				String state = release.sampledRelease() ? "EXCEPTION_ACCEPTED" : "QUALIFIED";
				String reason = release.sampledRelease() ? "原抽样方案整批接收，已核 MES 实际放行" : null;
				verdicts.put(entry.getKey(), new Verdict(entry.getKey(), state, unit, release.wholeReleased(),
							release.taskId(), release.eventId(), release.applicationId(), reason, release.stage()));
			}
		}
		return Map.copyOf(verdicts);
	}

	/** 未证明归属或完整性的任务保持缺口，已核的其他任务仍单列。 */
	private static InspectionStage summarizeStage(String phase, List<Fact> facts, boolean showHistory) {
		Fact first = facts.get(0);
		var seen = new HashSet<String>();
		var tasks = new ArrayList<InspectionStageTask>();
		boolean duplicate = false;
		for (Fact fact : facts) {
			if (fact.taskId() == null) {
				continue;
			}
			if (!seen.add(fact.taskId())) {
				duplicate = true;
				continue;
			}
			tasks.add(task(fact, showHistory));
		}
		List<InspectionStageTask> taskList = List.copyOf(tasks);
		if (first.stageIssue() != null) {
			return new InspectionStage(phase, "UNVERIFIED", first.stageIssue(), taskList);
		}
		if (duplicate || facts.stream().anyMatch(fact -> fact.recordCount() != first.recordCount())
					|| (first.recordCount() > 0 && taskList.size() != first.recordCount())) {
			return new InspectionStage(phase, "UNVERIFIED", "尚有报检记录无法逐项核对原报工归属", taskList);
		}
		if (first.recordCount() == 0 && taskList.isEmpty()) {
			return new InspectionStage(phase, "NOT_GENERATED", "原报工要求此阶段，当前尚未生成正式报检", taskList);
		}
		if (first.recordCount() != taskList.size()) {
			return new InspectionStage(phase, "UNVERIFIED", "当前阶段报检数与已核任务不一致", taskList);
		}
		Map<String, InspectionStageTask> byState = taskList.stream().collect(Collectors.toMap(
					InspectionStageTask::state, Function.identity(), (prior, next) -> prior));
		for (String status : INCOMPLETE_STATES) {
			var task = byState.get(status);
			if (task != null) {
				return new InspectionStage(phase, status, task.reason(), taskList);
			}
		}
		return new InspectionStage(phase, "APPLIED", null, taskList);
	}

	private static InspectionStageTask task(Fact fact, boolean showHistory) {
		String state = Objects.toString(fact.state(), "UNVERIFIED");
		if (!"APPLIED".equals(state) && !INCOMPLETE_STATES.contains(state)) {
			state = "UNVERIFIED";
		}
		return new InspectionStageTask(fact.taskId(), showHistory ? fact.sourceRequestId() : null,
					fact.qmsStatus(), fact.qmsResult(), state, fact.reason(), showHistory ? fact.eventId() : null,
					showHistory ? fact.eventType() : null,
					showHistory && fact.occurredAt() != null ? fact.occurredAt().toInstant().toString() : null,
					showHistory ? fact.applicationId() : null);
	}
}
