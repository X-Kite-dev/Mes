package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.mom.mes.dto.MesPackagingDTO;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 箱单原报工的只读查询。初封成员和重组后的成员均沿持久主键查回当前余额。 */
final class MesBoxReportSources {

	private MesBoxReportSources() {
	}

	/** 一次只查本页成员在实际组织引用的报工，历史空引用保留待核。 */
	static Map<Long, MesTaskReportEntity> load(MesTaskReportMapper mapper, Long tenant, String factory, List<Long> ids) {
		List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
		if (distinct.isEmpty()) {
			return Map.of();
		}
		return mapper.selectList(new LambdaQueryWrapper<MesTaskReportEntity>()
				.select(MesTaskReportEntity::getId, MesTaskReportEntity::getTenantId, MesTaskReportEntity::getFactoryCode,
						MesTaskReportEntity::getTaskCode, MesTaskReportEntity::getArrangeCode,
						MesTaskReportEntity::getProduceTaskCode, MesTaskReportEntity::getTransferCode, MesTaskReportEntity::getStatus,
						MesTaskReportEntity::getReportUnit, MesTaskReportEntity::getReportMode,
						MesTaskReportEntity::getExecutionKind, MesTaskReportEntity::getReportNum,
						MesTaskReportEntity::getEffectiveReportNum, MesTaskReportEntity::getCorrectedReportNum,
						MesTaskReportEntity::getQualityQuantityStatus, MesTaskReportEntity::getQualityReleasedNum,
						MesTaskReportEntity::getQualityPendingNum, MesTaskReportEntity::getQualityRejectedNum)
				.eq(MesTaskReportEntity::getTenantId, tenant).eq(MesTaskReportEntity::getFactoryCode, factory)
				.in(MesTaskReportEntity::getId, distinct))
				.stream().collect(Collectors.toMap(MesTaskReportEntity::getId, Function.identity()));
	}

	/** 当前内容按行自身派工核对，以支持同厂跨箱重组。 */
	static MesPackagingDTO.BoxReport forRecord(Map<Long, MesTaskReportEntity> sources, MesWrapRecordEntity row) {
		return verified(sources, row.getReportId(), row.getTenantId(), row.getFactoryCode(), row.getTaskCode(), row.getProcedureTaskCode(),
				row.getArrangeCode(), row.getTransferCode());
	}

	/** 来源主键及生产身份均须匹配。已冲销行无有效产出，未知历史状态仅返回可追溯的原号。 */
	static MesPackagingDTO.BoxReport verified(Map<Long, MesTaskReportEntity> sources, Long id, Long tenant,
			String factory, String task, String procedure, String arrange, String identifier) {
		MesTaskReportEntity report = id == null ? null : sources.get(id);
		if (report == null || tenant == null || !tenant.equals(report.getTenantId()) || !matches(factory, report.getFactoryCode())
				|| !matches(task, report.getTaskCode()) || !matches(procedure, report.getProduceTaskCode())
				|| !matches(arrange, report.getArrangeCode()) || !matches(identifier, report.getTransferCode())) {
			return null;
		}
		return currentReport(report);
	}

	/** 箱单和纠正预览读取同一笔原报工的实时余额，冲销后各分量归零。 */
	static MesPackagingDTO.BoxReport currentReport(MesTaskReportEntity report) {
		var balance = switch (Objects.toString(report.getStatus(), "")) {
			case "EFFECTIVE" -> MesReportOutputBalance.read(report);
			case "REVERSED" -> MesReportOutputBalance.EMPTY;
			default -> new MesReportOutputBalance(null, null, null, null);
		};
		return new MesPackagingDTO.BoxReport(report.getId().toString(), report.getReportUnit(), decimal(balance.effective()),
				decimal(balance.released()), decimal(balance.pending()), decimal(balance.rejected()));
	}

	private static boolean matches(String recorded, String actual) {
		return recorded != null && !recorded.isBlank() && recorded.equals(actual);
	}

	private static String decimal(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}
}
