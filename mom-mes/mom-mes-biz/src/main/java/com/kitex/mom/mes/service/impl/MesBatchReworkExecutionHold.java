package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 判退实物待确认投用时，按实际派工父单提供现场状态与命令门禁。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkExecutionHold {

	private static final String WAITING = "批返工请从指定工位办理判退实物接收";
	private static final String RECEIVED = "工位已接收返工实物，请从批返工开工入口办理";
	private static final String STARTED = "批返工已开工，后续报工按原判退实物办理";
	private static final String FINISHED = "批返工已完工，待复检产出请查原完工回执";

	private final MesTaskMapper workOrders;

	/** 为同一已授权工厂的工站页标记待投用的真实派工，不改变派工状态。 */
	void mark(List<MesTaskArrangeEntity> rows) {
		if (rows.isEmpty()) {
			return;
		}
		var first = rows.get(0);
		if (rows.stream().anyMatch(row -> !Objects.equals(row.getTenantId(), first.getTenantId())
				|| !Objects.equals(row.getFactoryCode(), first.getFactoryCode()))) {
			throw new CheckedException("派工列表的实际组织不一致，无法核对返工状态");
		}
		Set<String> taskCodes = rows.stream().map(MesTaskArrangeEntity::getTaskCode).collect(Collectors.toSet());
		Set<String> held = workOrders.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.select(MesTaskEntity::getCode, MesTaskEntity::getReworkRequestId)
				.eq(MesTaskEntity::getTenantId, first.getTenantId())
				.eq(MesTaskEntity::getFactoryCode, first.getFactoryCode())
				.in(MesTaskEntity::getCode, taskCodes)).stream()
				.filter(order -> MesBatchReworkDraftAuthority.owns(order.getReworkRequestId()))
				.map(MesTaskEntity::getCode).collect(Collectors.toSet());
		for (var row : rows) {
			boolean nativeBatch = held.contains(row.getTaskCode());
			// 第574、575节受控写入RECEIVE及PRODUCT时，分别提交永久点交、开工和首段原件。
			boolean started = nativeBatch && "PRODUCT".equals(row.getStatus()) && row.getStartTime() != null;
			boolean received = nativeBatch && ("RECEIVE".equals(row.getStatus()) || started)
					&& row.getActualWorksiteCode() != null && !row.getActualWorksiteCode().isBlank();
			row.setNativeBatchRework(nativeBatch);
			row.setBatchReworkStationReceived(received);
			row.setBatchReworkStarted(started);
			row.setBatchReworkExecutionHeld(nativeBatch);
		}
	}

	/** 从当前精确派工核对是否仍需确认本批判退实物的实际投用。 */
	String reason(MesTaskArrangeEntity arrange) {
		mark(List.of(arrange));
		if (Boolean.TRUE.equals(arrange.getNativeBatchRework()) && "FINISH".equals(arrange.getStatus())) {
			return FINISHED;
		}
		if (Boolean.TRUE.equals(arrange.getBatchReworkStarted())) {
			return STARTED;
		}
		if (Boolean.TRUE.equals(arrange.getBatchReworkStationReceived())) {
			return RECEIVED;
		}
		return Boolean.TRUE.equals(arrange.getBatchReworkExecutionHeld()) ? WAITING : null;
	}

	/** 已锁实际派工的通用执行命令必须先通过返工实物门禁。 */
	void requireReleased(MesTaskArrangeEntity arrange) {
		String reason = reason(arrange);
		if (reason != null) {
			throw new CheckedException(reason);
		}
	}
}
