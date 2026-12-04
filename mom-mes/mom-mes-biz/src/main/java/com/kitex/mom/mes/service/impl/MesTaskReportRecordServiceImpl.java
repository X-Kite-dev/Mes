package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.mom.mes.entity.MesTaskReportRecordEntity;
import com.kitex.mom.mes.enums.ReportRecordTypeEnum;
import com.kitex.mom.mes.mapper.MesTaskReportRecordMapper;
import com.kitex.mom.mes.mapper.MesTaskReportRecordMapper.OriginalDispatch;
import com.kitex.mom.mes.service.MesTaskReportRecordService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 生产报工-操作明细
 *
 * @author kitex
 * @since 2025-05-06
 */
@Service
@AllArgsConstructor
public class MesTaskReportRecordServiceImpl extends ServiceImpl<MesTaskReportRecordMapper, MesTaskReportRecordEntity> implements MesTaskReportRecordService {
	/** {@inheritDoc} */
	@Override
	public void fillOriginalDispatchIds(List<MesTaskReportRecordEntity> records, Long tenant, String factory) {
		var candidates = records.stream()
				.filter(row -> ReportRecordTypeEnum.REPORT.name().equals(row.getType()) && row.getReportId() != null
						&& Objects.equals(tenant, row.getTenantId()) && Objects.equals(factory, row.getFactoryCode()))
				.toList();
		if (candidates.isEmpty()) {
			return;
		}
		var reportIds = candidates.stream().map(MesTaskReportRecordEntity::getReportId).distinct().toList();
		var byReport = baseMapper.originalDispatches(tenant, factory, reportIds).stream()
				.collect(Collectors.toMap(OriginalDispatch::reportId, Function.identity()));
		for (var row : candidates) {
			var original = byReport.get(row.getReportId());
			if (original != null && Objects.equals(row.getTaskCode(), original.taskCode())
					&& Objects.equals(row.getProduceTaskCode(), original.produceTaskCode())
					&& Objects.equals(row.getArrangeCode(), original.arrangeCode())) {
				row.setArrangeId(original.arrangeId());
			}
		}
	}
}
