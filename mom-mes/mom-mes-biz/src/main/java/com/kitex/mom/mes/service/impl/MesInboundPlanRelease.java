package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptEntity;
import com.kitex.mom.mes.mapper.MesApsBatchAllocationMapper;
import com.kitex.mom.oms.dto.OmsOrderLifeCycleDTO;
import com.kitex.mom.oms.enums.OrderLongStateEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 核对成品入库的原计划份额，并在已锁住工单的事务内生成精确负向回写。 */
@Component
@RequiredArgsConstructor
class MesInboundPlanRelease {

	private final MesApsBatchAllocationMapper allocationMapper;

	/** 原事件号及回写说明。作废与实物红冲各有独立的永久请求号前缀。 */
	record Origin(String prefix, String eventId, String requestId, String operation, String reason) {
	}

	/** 沿原申请反向释放本次实际增加的计划份额；无来源计划的手工工单无需回写。 */
	List<OmsOrderLifeCycleDTO> allocate(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt,
			BigDecimal quantity, Origin source) {
		if (StrUtil.isBlank(task.getApsBatchNo())) {
			return StrUtil.isBlank(task.getPlanNo()) ? List.of()
					: List.of(callback(task, task.getPlanNo(), null, source, quantity.negate()));
		}
		var releases = apsReleases(task, receipt, quantity, true);
		List<OmsOrderLifeCycleDTO> callbacks = new ArrayList<>(releases.size());
		for (var release : releases) {
			var allocation = release.allocation();
			allocation.setInStockQuantity(allocation.getInStockQuantity().subtract(release.quantity()));
			require(allocationMapper.updateById(allocation) == 1, "APS批次入库分摊回冲失败");
			callbacks.add(callback(task, allocation.getIssueNo(), allocation.getIssueId(), source, release.quantity().negate()));
		}
		return List.copyOf(callbacks);
	}

	/** 仓库扣库前按正式冲回口径试算 APS 原份额；只读取当前快照，实际收件重新加锁核验。 */
	void requireApsSharesAvailable(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt, BigDecimal quantity) {
		if (StrUtil.isNotBlank(task.getApsBatchNo())) {
			apsReleases(task, receipt, quantity, false);
		}
	}

	private List<MesBatchInboundShares.Release> apsReleases(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt,
			BigDecimal quantity, boolean lock) {
		var allocations = allocationMapper.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
				.eq(MesApsBatchAllocationEntity::getTenantId, task.getTenantId())
				.eq(MesApsBatchAllocationEntity::getMesTaskId, task.getId())
				.eq(MesApsBatchAllocationEntity::getFactoryCode, task.getFactoryCode())
				.eq(MesApsBatchAllocationEntity::getApsBatchNo, task.getApsBatchNo())
				.orderByAsc(MesApsBatchAllocationEntity::getAllocationSeq).last(lock, "FOR UPDATE"));
		require(!allocations.isEmpty(), "APS批次工单缺少原来源分配账，无法回冲来源计划");
		BigDecimal oldTotal = BigDecimal.ZERO;
		BigDecimal capacity = BigDecimal.ZERO;
		for (var allocation : allocations) {
			BigDecimal old = number(allocation.getInStockQuantity());
			BigDecimal limit = allocation.getAllocatedQuantity();
			require(limit != null && limit.signum() > 0 && old.signum() >= 0 && old.compareTo(limit) <= 0,
					"APS批次来源的净入库量超出冻结额度");
			oldTotal = oldTotal.add(old);
			capacity = capacity.add(limit);
		}
		require(task.getNoticeNum() != null && capacity.compareTo(task.getNoticeNum()) == 0
						&& oldTotal.compareTo(number(task.getInStockNum())) == 0,
				"APS批次原来源分配账与工单不守恒，无法回冲来源计划");
		require(oldTotal.compareTo(quantity) >= 0, "APS批次累计入库量不足以释放原通知占用");
		return MesBatchInboundShares.release(task, receipt, allocations, quantity);
	}

	private OmsOrderLifeCycleDTO callback(MesTaskEntity task, String issueNo, Long issueId,
			Origin source, BigDecimal delta) {
		OmsOrderLifeCycleDTO result = new OmsOrderLifeCycleDTO();
		String requestId = source.prefix() + source.eventId() + ":"
				+ Objects.requireNonNullElse(issueId, issueNo);
		require(requestId.length() <= 200, "来源计划负向回写请求号长度超过 200");
		result.setRequestId(requestId);
		result.setNo(issueNo);
		result.setProductCode(task.getMatCode());
		result.setType("mes");
		result.setStatus(OrderLongStateEnum.WAREHOUSE.getCode());
		result.setFinishNum(delta);
		result.setContent(source.operation() + "，MES入库回执=" + source.requestId()
				+ "，本次来源计划回冲=" + delta.abs().stripTrailingZeros().toPlainString()
				+ "，原因=" + source.reason());
		return result;
	}

	private BigDecimal number(BigDecimal value) {
		return value == null ? BigDecimal.ZERO : value;
	}

	private void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
