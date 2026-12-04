package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO.InspectionReport;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO.Inspection;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesDispatchHistoryMapper;
import com.kitex.mom.mes.mapper.MesDispatchHistoryMapper.LateLastOrigin;
import com.kitex.mom.mes.support.MesQualityEvidenceSupport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 派工履历与计划回执共同使用的原报检核对规则。调用方负责先定位该组织内的实际报工。 */
final class MesReportQualityLinks {

	static final int PAGE_SIZE = 20;

	/** 已核实的原报检。优先匹配报工快照，冻结末检在报工后才建单时可用第 551 节原件取证。 */
	record Origin(long inspection, long record, String request, String stage, String order, String operation) {

		/** 仅 LAST 允许用原产出和建单凭证核后生成任务，正常引用仍从报工快照核对。 */
		LateLastOrigin lateLast(MesDispatchHistoryMapper mapper) {
			if (!"LAST".equals(stage)) {
				return null;
			}
			int version = mapper.lateLastProofVersion();
			return version > 0 ? new LateLastOrigin(inspection, record, request, version) : null;
		}

		/** 核对当前报工快照真实引用了本次任务的完整身份。 */
		boolean covers(MesTaskReportEntity candidate) {
			return MesQualityEvidenceSupport.reportTasks(candidate).stream().anyMatch(ref ->
					ref.inspectionId() == inspection && Objects.equals(record, ref.recordId())
							&& request.equals(ref.requestId()) && stage.equals(ref.stage())
							&& order.equals(ref.taskCode()) && operation.equals(ref.operationCode()));
		}
	}

	/** 本页确认的报工、缺证笔数和下一页候选起点。 */
	record Batch(List<InspectionReport> rows, int unverified, String nextAfter) {
	}

	/** 候选多取一行判定是否还有下页；仅有任务号、缺少原件的历史行按待核计数。 */
	static Batch page(List<MesDispatchHistoryMapper.InspectionCandidate> candidates, Origin origin) {
		var rows = new ArrayList<InspectionReport>();
		int unknown = 0;
		var page = candidates.subList(0, Math.min(candidates.size(), PAGE_SIZE));
		for (var candidate : page) {
			try {
				if (Boolean.TRUE.equals(candidate.getLateLast()) || origin.covers(candidate)) {
					rows.add(row(candidate, candidate.getShiftCode(), candidate.getShiftName()));
				} else {
					unknown++;
				}
			} catch (CheckedException invalidEvidence) {
				unknown++;
			}
		}
		String next = candidates.size() > PAGE_SIZE ? page.get(PAGE_SIZE - 1).getId().toString() : null;
		return new Batch(List.copyOf(rows), unknown, next);
	}

	/** 按 MES 原报工的基本单位投影有效量及当前质量余额。 */
	static InspectionReport row(MesTaskReportEntity report, String shiftCode, String shiftName) {
		return new InspectionReport(report.getArrangeCode(), report.getMatCode(), shiftCode, shiftName,
				report.getReportTime(), MesBoxReportSources.currentReport(report));
	}

	private MesReportQualityLinks() {
	}

	/** 先验报工留存的质量指纹，再按工序和建单请求核原件；旧引用保留任务号供人工核实。 */
	static List<Inspection> read(MesDispatchHistoryMapper mapper, Long tenant, String factory, MesTaskReportEntity report) {
		var references = MesQualityEvidenceSupport.reportTasks(report);
		var ids = references.stream().map(MesQualityEvidenceSupport.TaskReference::recordId)
				.filter(Objects::nonNull).distinct().toList();
		Map<Long, MesInspectionGenRecordEntity> records = new HashMap<>();
		if (!ids.isEmpty()) {
			for (var row : mapper.scopedQualityRecords(tenant, factory, report.getTaskCode(), report.getProduceTaskCode(), ids)) {
				records.put(row.getId(), row);
			}
		}
		return references.stream().map(ref -> {
			var row = records.get(ref.recordId());
			boolean verified = row != null && StrUtil.isNotBlank(ref.requestId()) && StrUtil.isNotBlank(ref.stage())
					&& Objects.equals(row.getInspectionId(), ref.inspectionId())
					&& Objects.equals(row.getSourceRequestId(), ref.requestId())
					&& Objects.equals(row.getInspectionType(), ref.stage())
					&& Objects.equals(report.getTaskCode(), ref.taskCode())
					&& Objects.equals(report.getProduceTaskCode(), ref.operationCode());
			return new Inspection(Long.toString(ref.inspectionId()), ref.stage(), ref.gateStatus(),
					verified ? row.getId().toString() : null, verified ? row.getSourceRequestId() : null);
		}).toList();
	}
}
