package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.feign.RemoteClassesService;
import com.kitex.mom.mdm.feign.RemoteEmployeeService;
import com.kitex.mom.mes.dto.MesBatchReworkIssueDTO;
import com.kitex.mom.mes.dto.MesDispatchAllocationDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkDispatchMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.mapper.MesDispatchAllocationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 在普通派工命令事务内核对批返工的原件、唯一工序和当前实际资源。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkDispatchAuthority {

	private static final String READY_FUNCTION = "mom_mes.batch_rework_dispatch_ready_573()";
	private static final String LOCK_FUNCTION = "mom_mes.lock_batch_rework_dispatch_573(bigint,text,text)";
	private static final String UNAVAILABLE = "批返工派工尚未就绪，请核对数据库第573节";
	private static final String INVALID = "批返工原件或待派工序已变化，请刷新原工单";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final MesBatchReworkDispatchMapper mapper;
	private final MesBatchReworkInputMapper capabilities;
	private final MesDispatchAllocationMapper allocations;
	private final MesBatchReworkIssueAuthority issues;
	private final RemoteClassesService shifts;
	private final RemoteEmployeeService employees;

	/** 给已获工厂读取权的工单页标注可进入首次派工的实际原工单。 */
	Set<Long> readyWorkOrders(long tenant, String factory, List<Long> candidates) {
		if (candidates.isEmpty() || !ready()) {
			return Set.of();
		}
		return Set.copyOf(mapper.readyWorkOrders(tenant, factory, candidates));
	}

	/** 配额页可预览的只是第572节当前下达工序。实际提交仍重新锁定原件。 */
	MesBatchReworkIssueDTO.View readyIssue(MesTaskEntity task) {
		if (!"ISSUE".equals(task.getStatus()) || !ready()) {
			return null;
		}
		MesBatchReworkIssueDTO.View issue = issues.read(task, null);
		return issue != null && issue.state() == MesBatchReworkIssueDTO.State.ISSUED ? issue : null;
	}

	/** 下达回执须完整指向当前工单待派工的同一个实际工序与批准数量。 */
	boolean matches(MesBatchReworkIssueDTO.View issue, MesProduceTaskEntity operation) {
		return issue != null && operation.getId() != null && issue.operationId().equals(operation.getId().toString())
				&& issue.operationCode().equals(operation.getCode()) && "WAIT".equals(operation.getStatus())
				&& operation.getNoticeNum() != null
				&& new BigDecimal(issue.quantity()).compareTo(operation.getNoticeNum()) == 0;
	}

	/**
	 * 永久原号重放在调用本方法之前处理。首次受理须在原工单根锁内取得原件、班次及人员证明。
	 * @return 批返工本次确已核验时为 true，普通工单沿原命令。
	 */
	boolean authorize(long tenant, String factory, MesDispatchAllocationDTO.Command command) {
		List<MesTaskEntity> tasks = allocations.tasks(tenant, factory, command.getTaskCode());
		require(tasks.size() == 1, "当前实际工厂未唯一找到派工工单");
		MesTaskEntity task = tasks.get(0);
		if (!MesBatchReworkPlanAuthority.owns(task)) {
			return false;
		}
		require(!command.getRequestId().startsWith("PC-"), "批返工须按原工单独立派工");
		require("ISSUE".equals(task.getStatus()), "批返工只允许对已下达工单首次派工");
		require(command.getLines().size() == 1, "批返工须把本次批准的全部数量派给一个工位");
		MesDispatchAllocationDTO.Line line = command.getLines().get(0);
		require(!line.getWorksiteCodes().contains(",") && !line.getWorkerCode().contains(","),
				"批返工只允许一个执行工位及一名正式执行员工");
		require(ready(), UNAVAILABLE);
		LockedIssue issue = decode(mapper.lock(tenant, factory, command.getTaskCode()));
		require(issue != null && task.getId().toString().equals(issue.workOrderId())
						&& task.getCode().equals(issue.workOrderCode()) && isUuid(issue.issueActionId())
						&& issue.operationId() != null && issue.operationId().matches("[1-9][0-9]{0,18}")
						&& line.getProduceTaskCode().equals(issue.operationCode()) && issue.unit() != null
						&& !issue.unit().isBlank(), INVALID);
		try {
			require(issue.quantity() != null && task.getNoticeNum() != null
							&& new BigDecimal(issue.quantity()).compareTo(task.getNoticeNum()) == 0
							&& line.getQuantity().compareTo(task.getNoticeNum()) == 0,
					"批返工必须完整派送本次批准的实际数量");
		} catch (NumberFormatException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
		verifyResources(tenant, factory, line);
		return true;
	}

	private boolean ready() {
		return Boolean.TRUE.equals(capabilities.available(READY_FUNCTION))
				&& Boolean.TRUE.equals(capabilities.available(LOCK_FUNCTION))
				&& Boolean.TRUE.equals(mapper.ready());
	}

	/** 核对 MDM 生成的日期班次和同厂在职员工，名称与编码一起冻结。 */
	private void verifyResources(long tenant, String factory, MesDispatchAllocationDTO.Line line) {
		var shiftResult = shifts.getClassesByCode(line.getShiftCode(), 1);
		require(shiftResult != null && shiftResult.isOk() && shiftResult.getData() != null,
				"无法核对当前工厂班次，请保留原派工号重试");
		var matchingShifts = shiftResult.getData().stream()
				.filter(shift -> shift != null && Objects.equals(shift.getTenantId(), tenant)
						&& factory.equals(shift.getFactoryCode()) && line.getShiftCode().equals(shift.getShiftCode())
						&& Boolean.TRUE.equals(shift.getStatus()))
				.toList();
		require(matchingShifts.size() == 1 && !line.getShiftName().isBlank()
						&& line.getShiftName().equals(matchingShifts.get(0).getShiftName()),
				"所选班次未在本厂唯一启用或名称已变化，请重新选择");
		var employeeResult = employees.getEmployeeByCode(line.getWorkerCode());
		require(employeeResult != null && employeeResult.isOk() && employeeResult.getData() != null,
				"无法核对当前工厂执行员工，请保留原派工号重试");
		var matchingWorkers = employeeResult.getData().stream()
				.filter(worker -> worker != null && Objects.equals(worker.getTenantId(), tenant)
						&& factory.equals(worker.getFactoryCode()) && line.getWorkerCode().equals(worker.getEmployeeCode())
						&& "1".equals(worker.getStatus()))
				.toList();
		require(matchingWorkers.size() == 1 && !line.getWorkerName().isBlank()
						&& line.getWorkerName().equals(matchingWorkers.get(0).getName()),
				"所选员工未在本厂唯一在职或姓名已变化，请重新选择");
	}

	private LockedIssue decode(String raw) {
		require(raw != null, INVALID);
		try {
			return JSON.readValue(raw, LockedIssue.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException(INVALID, invalid);
		}
	}

	private boolean isUuid(String value) {
		try {
			return value != null && UUID.fromString(value).toString().equals(value);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** 第572节首次实际下达及其当前保管状态经过原件锁后返回的业务事实。 */
	private record LockedIssue(String workOrderId, String workOrderCode, String issueActionId, String operationId,
			String operationCode, String quantity, String unit) {
	}
}
