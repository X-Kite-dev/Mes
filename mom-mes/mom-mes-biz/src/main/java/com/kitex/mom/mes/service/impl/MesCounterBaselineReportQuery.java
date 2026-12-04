package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesCounterBaselineReportDTO;
import com.kitex.mom.mes.entity.MesAutoReportEventEntity;
import com.kitex.mom.mes.entity.MesCounterBaselineCase;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesAutoReportEventMapper;
import com.kitex.mom.mes.mapper.MesCounterBaselineCaseMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/** 按原批准单核对设备累计计数归属的生产工单和首笔报工。 */
@Service
@RequiredArgsConstructor
public class MesCounterBaselineReportQuery {

	private final MesActualFactoryAccessService access;
	private final MesCounterBaselineCaseMapper cases;
	private final MesAutoReportEventMapper events;
	private final MesTaskReportMapper reports;
	private final MesTaskArrangeMapper arranges;

	/**
	 * 在同一数据库快照读取两次交接之间的首笔成功采集及其原凭证。
	 * @param ruleId 当前工厂的规则主键
	 * @param caseId 该规则已批准的交接单主键
	 * @return 原交接与报工回执。尚未报工时仍可区分等待中和交接已结束。
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesCounterBaselineReportDTO read(Long ruleId, Long caseId) {
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		var baseline = cases.selectOne(approved(tenant, factory, ruleId).eq(MesCounterBaselineCase::getId, caseId));
		if (baseline == null) {
			throw new CheckedException("当前工厂及规则下找不到这张已批准的基线交接单");
		}
		var anchor = events.selectOne(eventScope(tenant, factory).eq(MesAutoReportEventEntity::getId, baseline.getEventId()));
		if (anchor == null || !Objects.equals(anchor.getSourceEventId(), baseline.getSourceEventId())
				|| !Objects.equals(anchor.getSourceEventTime(), baseline.getEventTime())
				|| !sameQuantity(anchor.getRawValue(), baseline.getCounterValue())) {
			throw new CheckedException("交接单与设备边界原件不一致，无法核对首笔报工");
		}
		// 规则锁使累计事件时间严格递增。下次批准的边界事件本身不产生报工。
		var next = cases.selectOne(approved(tenant, factory, ruleId)
				.select(MesCounterBaselineCase::getEventTime)
				.gt(MesCounterBaselineCase::getEventTime, baseline.getEventTime())
				.orderByAsc(MesCounterBaselineCase::getEventTime).last("LIMIT 1"));
		var query = eventScope(tenant, factory)
				.eq(MesAutoReportEventEntity::getRuleId, ruleId)
				.eq(MesAutoReportEventEntity::getDeviceCode, anchor.getDeviceCode())
				.eq(MesAutoReportEventEntity::getEventIdentifier, anchor.getEventIdentifier())
				.eq(MesAutoReportEventEntity::getStatus, "SUCCESS")
				.gt(MesAutoReportEventEntity::getSourceEventTime, baseline.getEventTime());
		if (next != null) {
			query.lt(MesAutoReportEventEntity::getSourceEventTime, next.getEventTime());
		}
		var first = events.selectList(query.orderByAsc(MesAutoReportEventEntity::getSourceEventTime).last("LIMIT 2"));
		if (first.size() == 2 && first.get(0).getSourceEventTime().equals(first.get(1).getSourceEventTime())) {
			throw new CheckedException("该交接单有同一采集时刻的多笔成功事件，无法判定首笔");
		}
		var previous = cases.selectOne(approved(tenant, factory, ruleId)
				.eq(MesCounterBaselineCase::getArrangeCode, baseline.getArrangeCode())
				.lt(MesCounterBaselineCase::getEventTime, baseline.getEventTime())
				.orderByDesc(MesCounterBaselineCase::getEventTime).last("LIMIT 1"));
		var takeovers = cases.manualReports(tenant, factory, baseline.getArrangeCode(),
				previous == null ? null : previous.getEventTime(), baseline.getEventTime());
		return new MesCounterBaselineReportDTO(tenant.toString(), factory, ruleId.toString(), caseId.toString(),
				baseline.getArrangeCode(), anchor.getSourceEventId(), anchor.getRawValue().toPlainString(),
				next != null, first.isEmpty() ? null : receipt(baseline, first.get(0)), takeovers,
				takeovers.isEmpty() || previous == null ? null : lastDeviceReport(previous, baseline));
	}

	/** 老交接单缺少换算快照或多笔事件同时采集时，保留本次交接结果，不推定上一笔设备产出。 */
	private MesCounterBaselineReportDTO.Receipt lastDeviceReport(MesCounterBaselineCase previous,
			MesCounterBaselineCase current) {
		var found = events.selectList(eventScope(current.getTenantId(), current.getFactoryCode())
				.eq(MesAutoReportEventEntity::getRuleId, current.getRuleId())
				.eq(MesAutoReportEventEntity::getArrangeCode, current.getArrangeCode())
				.eq(MesAutoReportEventEntity::getStatus, "SUCCESS")
				.gt(MesAutoReportEventEntity::getSourceEventTime, previous.getEventTime())
				.lt(MesAutoReportEventEntity::getSourceEventTime, current.getEventTime())
				.orderByDesc(MesAutoReportEventEntity::getSourceEventTime).last("LIMIT 2"));
		if (found.isEmpty() || (found.size() == 2
				&& found.get(0).getSourceEventTime().equals(found.get(1).getSourceEventTime()))
				|| !matchesConversion(previous, found.get(0))) {
			return null;
		}
		return receipt(previous, found.get(0));
	}

	private LambdaQueryWrapper<MesAutoReportEventEntity> eventScope(Long tenant, String factory) {
		return new LambdaQueryWrapper<MesAutoReportEventEntity>()
				.eq(MesAutoReportEventEntity::getTenantId, tenant).eq(MesAutoReportEventEntity::getFactoryCode, factory);
	}

	private LambdaQueryWrapper<MesCounterBaselineCase> approved(Long tenant, String factory, Long ruleId) {
		return new LambdaQueryWrapper<MesCounterBaselineCase>()
				.eq(MesCounterBaselineCase::getTenantId, tenant).eq(MesCounterBaselineCase::getFactoryCode, factory)
				.eq(MesCounterBaselineCase::getRuleId, ruleId).eq(MesCounterBaselineCase::getStatus, "APPROVED");
	}

	/** 期间首笔必须同时持有本次交接的换算快照和按该事件生成的原报工，冲销后仍展示原件。 */
	private MesCounterBaselineReportDTO.Receipt receipt(MesCounterBaselineCase baseline, MesAutoReportEventEntity event) {
		if (event.getReportId() == null || !baseline.getArrangeCode().equals(event.getArrangeCode())
				|| !matchesConversion(baseline, event)) {
			throw new CheckedException("首笔成功事件缺少与本次交接一致的换算凭证，请核原设备台账");
		}
		var report = reports.selectOne(new LambdaQueryWrapper<MesTaskReportEntity>()
				.eq(MesTaskReportEntity::getTenantId, baseline.getTenantId())
				.eq(MesTaskReportEntity::getFactoryCode, baseline.getFactoryCode())
				.eq(MesTaskReportEntity::getId, event.getReportId())
				.eq(MesTaskReportEntity::getArrangeCode, baseline.getArrangeCode())
				.eq(MesTaskReportEntity::getRequestId, "AUTO_EVENT:" + event.getId())
				.eq(MesTaskReportEntity::getSourceEventId, event.getSourceEventId())
				.eq(MesTaskReportEntity::getDeviceCode, event.getDeviceCode())
				.eq(MesTaskReportEntity::getType, "AUTO"));
		if (report == null || StrUtil.isBlank(report.getTaskCode())
				|| !sameQuantity(report.getReportNum(), event.getResolvedQuantity())) {
			throw new CheckedException("设备成功事件与原工单报工的归属或数量不一致");
		}
		var quality = new MesCounterBaselineReportDTO.Quality(report.getQualityQuantityStatus(),
				decimal(report.getQualityReleasedNum()), decimal(report.getQualityPendingNum()),
				decimal(report.getQualityRejectedNum()));
		return new MesCounterBaselineReportDTO.Receipt(report.getId().toString(), report.getTaskCode(),
				event.getSourceEventId(), event.getSourceEventTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
				event.getRawValue().toPlainString(),
				report.getReportNum().toPlainString(), decimal(report.getEffectiveReportNum()),
				report.getReportUnit(), report.getStatus(), quality, finalOperation(report));
	}

	/** 只有同组织、工单和工序任务的原派工能确定末序身份；历史缺口不妨碍核对原设备读数。 */
	private Boolean finalOperation(MesTaskReportEntity report) {
		if (StrUtil.isBlank(report.getProduceTaskCode())) {
			return null;
		}
		var matches = arranges.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.select(MesTaskArrangeEntity::getId, MesTaskArrangeEntity::getLastRoute)
				.eq(MesTaskArrangeEntity::getTenantId, report.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, report.getFactoryCode())
				.eq(MesTaskArrangeEntity::getTaskCode, report.getTaskCode())
				.eq(MesTaskArrangeEntity::getProduceTaskCode, report.getProduceTaskCode())
				.eq(MesTaskArrangeEntity::getCode, report.getArrangeCode())
				.last("LIMIT 2"));
		return matches.size() == 1 ? matches.get(0).getLastRoute() : null;
	}

	private String decimal(BigDecimal value) {
		return value == null ? null : value.toPlainString();
	}

	/** 零增量可能已推进上次事件号，但首笔正增量的上次读数仍须等于交接值。 */
	private boolean matchesConversion(MesCounterBaselineCase baseline, MesAutoReportEventEntity event) {
		try {
			JSONObject snapshot = JSONUtil.parseObj(event.getConversionSnapshot());
			JSONObject rule = snapshot.getJSONObject("rule");
			if (rule == null || !"MES_AUTO_CONVERSION_V1".equals(snapshot.getStr("version"))
					|| !event.getId().toString().equals(snapshot.getStr("eventId"))
					|| !event.getSourceEventId().equals(snapshot.getStr("sourceEventId"))
					|| !event.getArrangeCode().equals(snapshot.getStr("arrangeCode"))
					|| !sameQuantity(event.getResolvedQuantity(), snapshot.getBigDecimal("quantity"))
					|| !"CUMULATIVE".equals(rule.getStr("quantityMode"))
					|| !baseline.getId().toString().equals(rule.getStr("counterBaselineCaseId"))
					|| !baseline.getRuleId().toString().equals(rule.getStr("id"))
					|| !baseline.getTenantId().toString().equals(rule.getStr("tenantId"))
					|| !baseline.getFactoryCode().equals(rule.getStr("factoryCode"))
					|| !event.getDeviceCode().equals(rule.getStr("deviceCode"))
					|| !event.getEventIdentifier().equals(rule.getStr("eventIdentifier"))
					|| !baseline.getArrangeCode().equals(rule.getStr("counterArrangeCode"))
					|| !sameQuantity(baseline.getCounterValue(), rule.getBigDecimal("lastCounterValue"))) {
				return false;
			}
			BigDecimal multiplier = rule.getBigDecimal("quantityMultiplier", BigDecimal.ONE);
			if (event.getRawValue() == null) {
				return false;
			}
			BigDecimal increase = event.getRawValue().subtract(baseline.getCounterValue());
			return increase.signum() > 0 && multiplier.signum() > 0
					&& sameQuantity(event.getResolvedQuantity(), increase.multiply(multiplier));
		} catch (RuntimeException invalidSnapshot) {
			return false;
		}
	}

	private boolean sameQuantity(BigDecimal first, BigDecimal second) {
		return first != null && second != null && first.compareTo(second) == 0;
	}
}
