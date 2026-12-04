package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.entity.MesTravelerEntity;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.mapper.MesTaskReportUnqualifiedMapper;
import com.kitex.mom.mes.mapper.MesTravelerMapper;
import com.kitex.mom.mes.util.MesPredecessorPassEvidence;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 按规范卡码和实际工序核普通生产轮次的可报量。写入方在原工单锁内重读，扫码预览复用同一计算。 */
@Component
@RequiredArgsConstructor
public class MesTravelerQuantityService {
	private final MesTravelerMapper travelers;
	private final MesTaskReportMapper reports;
	private final MesTaskReportUnqualifiedMapper defects;

	/** 读取当前派工、规范卡及其直接前序的事实。首站尚未绑卡时没有前序数量上限。 */
	public BigDecimal available(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, String card) {
		return balance(arrange, predecessors, card).available();
	}

	/** 从原工序读取同一卡的当前数量依据，同时供报工门禁和过站后只读对账使用。 */
	NodeBalance balance(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, String card) {
		return balance(arrange, predecessors, card, (BigDecimal) null);
	}

	/** 委外签收库存已经扣过本节点使用量，单独作为剩余额度；只对普通上游口径减历史报工。 */
	NodeBalance balance(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, String card,
			BigDecimal outsourcedRemaining) {
		var travelerRows = travelers.selectList(new LambdaQueryWrapper<MesTravelerEntity>()
				.eq(MesTravelerEntity::getTenantId, arrange.getTenantId())
				.eq(MesTravelerEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTravelerEntity::getTravelerCode, card));
		if (predecessors.isEmpty() && outsourcedRemaining == null) {
			return balance(arrange, predecessors, card, travelerRows, List.of(), List.of(), null);
		}
		List<String> taskCodes = new ArrayList<>(predecessors.stream().map(MesProduceTaskEntity::getCode).toList());
		taskCodes.add(arrange.getProduceTaskCode());
		var good = reports.selectList(new LambdaQueryWrapper<MesTaskReportEntity>()
				.select(MesTaskReportEntity::getId, MesTaskReportEntity::getTenantId, MesTaskReportEntity::getFactoryCode,
						MesTaskReportEntity::getTaskCode, MesTaskReportEntity::getProduceTaskCode,
						MesTaskReportEntity::getTransferCode, MesTaskReportEntity::getRouteReturnId,
						MesTaskReportEntity::getStatus, MesTaskReportEntity::getReportNum, MesTaskReportEntity::getEffectiveReportNum,
						MesTaskReportEntity::getQualityQuantityStatus, MesTaskReportEntity::getQualityReleasedNum)
				.eq(MesTaskReportEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskReportEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTaskReportEntity::getTaskCode, arrange.getTaskCode())
				.eq(MesTaskReportEntity::getTransferCode, card)
				.in(MesTaskReportEntity::getProduceTaskCode, taskCodes)
				.isNull(MesTaskReportEntity::getRouteReturnId));
		var ng = defects.selectList(defectQuery(arrange.getTenantId(), arrange.getFactoryCode(), List.of(card))
				.eq(MesTaskReportUnqualifiedEntity::getTaskCode, arrange.getTaskCode())
				.eq(MesTaskReportUnqualifiedEntity::getProduceTaskCode, arrange.getProduceTaskCode()));
		return balance(arrange, predecessors, card, travelerRows, good, ng, outsourcedRemaining);
	}

	/** 扫码候选共用一次不良来源读取，再按每行派工、任务和规范码分别核量。 */
	List<MesTaskReportUnqualifiedEntity> defects(Long tenant, String factory, Collection<String> cards) {
		return cards.isEmpty() ? List.of() : defects.selectList(defectQuery(tenant, factory, cards));
	}

	private LambdaQueryWrapper<MesTaskReportUnqualifiedEntity> defectQuery(Long tenant, String factory,
			Collection<String> cards) {
		return new LambdaQueryWrapper<MesTaskReportUnqualifiedEntity>()
				.select(MesTaskReportUnqualifiedEntity::getTenantId, MesTaskReportUnqualifiedEntity::getFactoryCode,
						MesTaskReportUnqualifiedEntity::getTaskCode, MesTaskReportUnqualifiedEntity::getProduceTaskCode,
						MesTaskReportUnqualifiedEntity::getTransferCode, MesTaskReportUnqualifiedEntity::getUnqualifiedNum)
				.eq(MesTaskReportUnqualifiedEntity::getTenantId, tenant)
				.eq(MesTaskReportUnqualifiedEntity::getFactoryCode, factory)
				.in(MesTaskReportUnqualifiedEntity::getTransferCode, cards);
	}

	/**
	 * 普通轮次按一张卡在每个实际前序的有效放行量取最小值，再扣本节点已报合格及不良量。
	 * 首序绑卡量是首次合格产出，首站没有上游投入账。历史归属、数量或质量事实有歧义时停止办理。
	 */
	BigDecimal available(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, String card,
			List<MesTravelerEntity> travelerRows, List<MesTaskReportEntity> good, List<MesTaskReportUnqualifiedEntity> ng) {
		return balance(arrange, predecessors, card, travelerRows, good, ng).available();
	}

	/** 前序限额受首绑和所有直接前序共同限制。账面差额保留负值供查账，写入额度最低为零。 */
	record NodeBalance(BigDecimal supply, BigDecimal good, BigDecimal defects) {
		BigDecimal difference() {
			return supply == null ? null : supply.subtract(good).subtract(defects);
		}

		BigDecimal available() {
			BigDecimal difference = difference();
			return difference == null ? null : difference.max(BigDecimal.ZERO);
		}
	}

	/** 同一批扫码读数或一次事务内的查账均沿用这一数量计算，首序没有上游交接账。 */
	NodeBalance balance(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, String card,
			List<MesTravelerEntity> travelerRows, List<MesTaskReportEntity> good, List<MesTaskReportUnqualifiedEntity> ng) {
		return balance(arrange, predecessors, card, travelerRows, good, ng, null);
	}

	/** 共用卡首绑、普通前序和已报数量；实际委外余量已扣减，把它加回已报量后再与总供给取小。 */
	NodeBalance balance(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, String card,
			List<MesTravelerEntity> travelerRows, List<MesTaskReportEntity> good, List<MesTaskReportUnqualifiedEntity> ng,
			BigDecimal outsourcedRemaining) {
		var bound = travelerRows.stream().filter(row -> Objects.equals(card, row.getTravelerCode())
				&& Objects.equals(arrange.getTenantId(), row.getTenantId())
				&& Objects.equals(arrange.getFactoryCode(), row.getFactoryCode())).toList();
		BigDecimal limit = null;
		if (!bound.isEmpty()) {
			var traveler = bound.get(0);
			if (bound.size() != 1 || !Objects.equals(arrange.getTaskCode(), traveler.getTaskCode())
					|| !Objects.equals(arrange.getMatCode(), traveler.getMatCode())) {
				throw new CheckedException("流转卡绑定的工单或物料与派工不符，请核对原卡");
			}
			limit = traveler.getInitialQuantity();
			if (limit == null || limit.signum() <= 0) {
				throw new CheckedException("缺少有效的首序绑卡数量，请核对原记录");
			}
		}
		if (predecessors.isEmpty() && outsourcedRemaining == null) {
			return new NodeBalance(limit, BigDecimal.ZERO, BigDecimal.ZERO);
		}
		for (var predecessor : predecessors) {
			var passed = good.stream().filter(row -> MesPredecessorPassEvidence.matches(row, predecessor, card)).toList();
			if (passed.size() != 1) {
				throw new CheckedException("流转卡在前序任务 " + predecessor.getCode() + " 缺少唯一有效报工");
			}
			BigDecimal released = released(passed.get(0));
			limit = limit == null ? released : limit.min(released);
		}
		BigDecimal effectiveGood = BigDecimal.ZERO;
		for (var row : good) {
			if (row.getRouteReturnId() == null && (row.getStatus() == null || "EFFECTIVE".equals(row.getStatus()))
					&& sameNode(arrange, card, row.getTenantId(), row.getFactoryCode(), row.getTaskCode(),
							row.getProduceTaskCode(), row.getTransferCode())) {
				BigDecimal used = effectiveQuantity(row);
				if (used == null || used.signum() < 0) {
					throw new CheckedException("流转卡本工序原报工有效量待核对");
				}
				effectiveGood = effectiveGood.add(used);
			}
		}
		BigDecimal defective = BigDecimal.ZERO;
		for (var row : ng) {
			if (sameNode(arrange, card, row.getTenantId(), row.getFactoryCode(), row.getTaskCode(),
					row.getProduceTaskCode(), row.getTransferCode())) {
				if (row.getUnqualifiedNum() == null || row.getUnqualifiedNum().signum() <= 0) {
					throw new CheckedException("流转卡本工序已有不良记录的数量异常，请核对原记录");
				}
				defective = defective.add(row.getUnqualifiedNum());
			}
		}
		if (outsourcedRemaining != null) {
			BigDecimal supply = outsourcedRemaining.add(effectiveGood).add(defective);
			limit = limit == null ? supply : limit.min(supply);
		}
		return new NodeBalance(limit, effectiveGood, defective);
	}

	private boolean sameNode(MesTaskArrangeEntity arrange, String card, Long tenant, String factory,
			String task, String process, String identifier) {
		return Objects.equals(tenant, arrange.getTenantId()) && Objects.equals(factory, arrange.getFactoryCode())
				&& Objects.equals(task, arrange.getTaskCode()) && Objects.equals(process, arrange.getProduceTaskCode())
				&& Objects.equals(identifier, card);
	}

	private BigDecimal effectiveQuantity(MesTaskReportEntity report) {
		return report.getEffectiveReportNum() == null ? report.getReportNum() : report.getEffectiveReportNum();
	}

	private BigDecimal released(MesTaskReportEntity report) {
		BigDecimal effective = effectiveQuantity(report);
		String status = report.getQualityQuantityStatus();
		if ("NOT_REQUIRED".equals(status)) {
			return effective;
		}
		BigDecimal quantity = report.getQualityReleasedNum();
		if (status == null || !Set.of("PENDING", "PARTIAL", "RELEASED", "REJECTED").contains(status)
				|| quantity == null || quantity.signum() < 0 || quantity.compareTo(effective) > 0
				|| (("PENDING".equals(status) || "REJECTED".equals(status)) && quantity.signum() > 0)) {
			throw new CheckedException("前序报工 " + report.getId() + " 的质量放行量待核对");
		}
		return quantity;
	}

	/** GOOD 和 NG 均消耗同一节点额度。返回这次接受前的卡额度，供正式过站履历留存；首序未绑卡时可空。 */
	public BigDecimal requireAvailable(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors,
			String card, BigDecimal requested) {
		return requireAvailable(arrange, predecessors, card, requested, null);
	}

	/** 按真实卡库存与普通前序共同检查接收派工的本次额度。 */
	BigDecimal requireAvailable(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors,
			String card, BigDecimal requested, BigDecimal outsourcedRemaining) {
		BigDecimal limit = balance(arrange, predecessors, card, outsourcedRemaining).available();
		if (requested == null || requested.signum() <= 0) {
			throw new CheckedException("流转卡本次报工数量必须大于零");
		}
		if (limit != null && requested.compareTo(limit) > 0) {
			throw new CheckedException("流转卡 " + card + " 在本工序最多可报 " + limit.stripTrailingZeros().toPlainString());
		}
		return limit;
	}
}
