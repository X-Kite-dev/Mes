package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesEngineeringLaborStandardDTO.Adoption;
import com.kitex.mom.mes.dto.MesEngineeringLaborStandardDTO.Node;
import com.kitex.mom.mes.dto.MesEngineeringLaborStandardDTO.View;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.FrozenStandard;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.StandardComparison;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 把实际工时按原派工和稳定节点关联原工程、接收采用账，供车间与工艺岗位核对。 */
@Service
@RequiredArgsConstructor
public class MesProductionTimeStandardComparisonService {

	private final MesProductionTimeService time;
	private final MesEngineeringLaborStandardService engineering;
	private final MesTaskArrangeMapper arrangements;
	private final MesProduceTaskMapper processes;
	private final MesDispatchTimeReconciliation reconciliation;

	/**
	 * 在同一快照读取当前授权工厂的实际区间与原接收依据。历史缺少采用账时仍可核实际工时。
	 * 工程标准保留原批量和单位，派工加工时长及人工申报仍按原工时口径取数。
	 *
	 * @param input 精确到工单、工序任务及派工的查询，含原起止时间和车间、班次条件
	 * @return 原派工工时及其可核验的工程标准来源
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public StandardComparison compare(Query input) {
		if (input == null || !text(input.getTaskCode()) || !text(input.getProduceTaskCode())
				|| !text(input.getArrangeCode()) || text(input.getIdentifier()) || text(input.getIdentifierType())
				|| "WORKPIECE".equals(input.getGroupBy())) {
			throw new CheckedException("请选择一张明确派工查看标准与工时");
		}
		var snapshot = time.capture(input);
		Query query = snapshot.query();
		Long tenant = TenantContextHolder.getTenantId();
		String factory = snapshot.factory();
		var arrange = arrange(tenant, factory, query);
		var process = process(tenant, factory, query);
		var standard = matchStandard(engineering.view(query.getTaskCode()), arrange, process);
		var actual = new MesProductionTimeCalculator().calculate(query, snapshot.facts(), snapshot.observedAt());
		List<String> gaps = new ArrayList<>(actual.getDataGaps());
		if (snapshot.orphaned() > 0) {
			gaps.add("另有 " + snapshot.orphaned() + " 条工时来源缺少原派工关联，待核对");
		}
		return new StandardComparison(factory, query, arrange.getId().toString(), arrange.getSourceRouteNodeCode(),
				arrange.getRouteCode(), snapshot.observedAt(), standard.original(), standard.adopted(), standard.adoption(),
				standard.gap(), actual.getTotals(), actual.getDetailTotal(), List.copyOf(gaps),
				reconciliation.read(tenant, arrange, standard.adopted(), snapshot, actual.getTotals()));
	}

	/** 原派工主键可消除同号歧义；旧请求只有编码时仍要求唯一归属。 */
	private MesTaskArrangeEntity arrange(Long tenant, String factory, Query query) {
		var matches = arrangements.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.select(MesTaskArrangeEntity::getId, MesTaskArrangeEntity::getSourceRouteNodeCode,
						MesTaskArrangeEntity::getRouteCode, MesTaskArrangeEntity::getWorkshopCode, MesTaskArrangeEntity::getShiftCode,
						MesTaskArrangeEntity::getStatus, MesTaskArrangeEntity::getStartTime, MesTaskArrangeEntity::getFinishTime,
						MesTaskArrangeEntity::getMatCode, MesTaskArrangeEntity::getTenantId, MesTaskArrangeEntity::getFactoryCode,
						MesTaskArrangeEntity::getTaskCode, MesTaskArrangeEntity::getProduceTaskCode, MesTaskArrangeEntity::getCode)
				.eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getCode, query.getArrangeCode())
				.eq(query.getArrangeId() != null, MesTaskArrangeEntity::getId,
						query.getArrangeId() == null ? null : Long.valueOf(query.getArrangeId()))
				.eq(MesTaskArrangeEntity::getTaskCode, query.getTaskCode())
				.eq(MesTaskArrangeEntity::getProduceTaskCode, query.getProduceTaskCode()).last("LIMIT 2"));
		if (matches.size() != 1) {
			throw new CheckedException("当前工厂未找到唯一的原派工");
		}
		var arrange = matches.get(0);
		if ((query.getWorkshopCode() != null && !query.getWorkshopCode().equals(arrange.getWorkshopCode()))
				|| (query.getShiftCode() != null && !query.getShiftCode().equals(arrange.getShiftCode()))) {
			throw new CheckedException("原派工已不在所选车间或班次范围内");
		}
		return arrange;
	}

	/** 标准沿派工的原工序任务定位，重复主工序按稳定节点区分。 */
	private MesProduceTaskEntity process(Long tenant, String factory, Query query) {
		var matches = processes.selectList(new LambdaQueryWrapper<MesProduceTaskEntity>()
				.select(MesProduceTaskEntity::getSourceRouteNodeCode, MesProduceTaskEntity::getRouteCode)
				.eq(MesProduceTaskEntity::getTenantId, tenant).eq(MesProduceTaskEntity::getFactoryCode, factory)
				.eq(MesProduceTaskEntity::getTaskCode, query.getTaskCode())
				.eq(MesProduceTaskEntity::getCode, query.getProduceTaskCode()).last("LIMIT 2"));
		if (matches.size() > 1) {
			throw new CheckedException("原工序任务编码不唯一，无法核定该派工采用的工程依据");
		}
		return matches.isEmpty() ? null : matches.get(0);
	}

	/** 只有原派工主键、采用批准层和原文指纹同时对上才认定实际采用。 */
	private StandardMatch matchStandard(View view, MesTaskArrangeEntity arrange, MesProduceTaskEntity process) {
		if (process == null || !text(arrange.getSourceRouteNodeCode()) || !text(arrange.getRouteCode())
				|| !Objects.equals(arrange.getSourceRouteNodeCode(), process.getSourceRouteNodeCode())
				|| !Objects.equals(arrange.getRouteCode(), process.getRouteCode())) {
			return new StandardMatch(null, null, null, "派工与原工序的稳定节点归属待核");
		}
		var nodes = view.nodes().stream()
				.filter(node -> arrange.getSourceRouteNodeCode().equals(node.routeNodeCode())).toList();
		if (nodes.size() != 1 || !arrange.getRouteCode().equals(nodes.get(0).processCode())) {
			return new StandardMatch(null, null, null, "原工程未提供与派工一致的唯一工序节点");
		}
		Node node = nodes.get(0);
		FrozenStandard original = "FROZEN_SOURCE".equals(node.sourceState())
				? new FrozenStandard(view.releaseId(), node.sourceFingerprint(), node.basis(), node.standards(), node.laborQuota())
				: null;
		var adoptions = node.adoptions().stream().filter(row -> arrange.getId().toString().equals(row.arrangeId())).toList();
		if (adoptions.size() != 1) {
			return new StandardMatch(original, null, null, "本派工缺少可唯一核验的接收采用记录");
		}
		var adoption = adoptions.get(0);
		var approved = node.approved();
		if (adoption.changeId() == null && original != null && text(adoption.sourceFingerprint())
				&& adoption.sourceFingerprint().equals(original.sourceFingerprint())) {
			return new StandardMatch(original, original, adoption, null);
		}
		if (adoption.changeId() != null && approved != null && adoption.changeId().equals(approved.changeId())
				&& text(adoption.sourceFingerprint()) && adoption.sourceFingerprint().equals(approved.sourceFingerprint())) {
			// 在途工时变更只允许改目标节点的原工时封套。节点定额规则随原包等价核验，保持与获批目标一致。
			var adopted = new FrozenStandard(approved.releaseId(), approved.sourceFingerprint(), approved.basis(),
					approved.standards(), node.laborQuota());
			return new StandardMatch(original, adopted, adoption, null);
		}
		return new StandardMatch(original, null, adoption, "接收记录的标准版本或原文指纹待核");
	}

	private boolean text(String value) {
		return value != null && !value.isBlank();
	}

	private record StandardMatch(FrozenStandard original, FrozenStandard adopted, Adoption adoption, String gap) {
	}
}
