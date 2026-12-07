package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesOutsourceNgReverseCommand;
import com.kitex.mom.mes.dto.MesOutsourceNgReverseCommand.Action;
import com.kitex.mom.mes.mapper.MesOutsourceNgReverseStore;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskReportUnqualifiedMapper;
import com.kitex.mom.mes.service.MesApsSourceQuantityService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Objects;

/** 同一原接续隔离的异岗纠正事务，核减实际不良累计并排队通知原来源计划。 */
@Service
@RequiredArgsConstructor
public class MesOutsourceNgReverseService {

	private static final String VIEW = "mesTaskReportReverse:view";
	private static final String APPLY = "mesTaskReportReverse:apply";
	private static final String REVIEW = "mesTaskReportReverse:review";
	private static final String CAPTURE = "mesTaskReport:ngCapture";

	private final MesActualFactoryAccessService factories;
	private final PermissionService permissions;
	private final MesOutsourceNgReverseStore store;
	private final MesTaskMapper tasks;
	private final MesTaskReportUnqualifiedMapper reports;
	private final MesApsSourceQuantityService plan;
	private final ObjectMapper json;

	/** 查询当前岗位可办理的动作和永久历史。原采集人按本人原单查询。 */
	@Transactional(readOnly = true)
	public ObjectNode desk(String captureId) {
		long capture = id(captureId);
		var scope = scope(false);
		if (!store.ready()) {
			var unavailable = json.createObjectNode().put("captureId", captureId).put("available", false)
					.put("canApply", false).put("canReview", false).put("canApprove", false).put("canWithdraw", false)
					.put("blockedReason", "当前工厂尚未部署委外接续不良纠正保护");
			unavailable.putArray("history");
			return inScope(unavailable, scope);
		}
		var result = original(scope, capture);
		var active = result.path("activeApplication");
		if (active instanceof ObjectNode application) {
			application.put("actorCode", application.path("applicantCode").asText())
					.put("reason", application.path("applyReason").asText());
		}
		boolean pending = "SUBMITTED".equals(active.path("status").asText());
		boolean sameActor = Long.toString(scope.actor()).equals(active.path("applicantId").asText());
		boolean sameAccount = scope.account().equals(active.path("applicantCode").asText());
		boolean canReview = pending && !sameActor && !sameAccount && permissions.hasPermission(REVIEW);
		boolean eligible = result.path("eligible").asBoolean();
		result.put("available", true).put("canApply", eligible && !pending && permissions.hasPermission(APPLY))
				.put("canReview", canReview).put("canApprove", eligible && canReview)
				.put("canWithdraw", pending && sameActor && sameAccount && permissions.hasPermission(APPLY));
		for (JsonNode event : result.path("history")) {
			enrichReceipt(scope, (ObjectNode) event);
		}
		return inScope(result, scope);
	}

	/** 恢复同一个当前组织、原隔离及请求号的永久动作。无回执时返回空。 */
	@Transactional(readOnly = true)
	public ObjectNode receipt(String captureId, String requestId) {
		long capture = id(captureId);
		checkRequest(requestId);
		var scope = scope(false);
		require(store.ready(), "当前工厂尚未部署委外接续不良纠正保护");
		original(scope, capture);
		var event = object(store.receipt(scope.tenant(), scope.factory(), capture, requestId));
		return event == null ? null : enrichReceipt(scope, event);
	}

	/** 按原号办理本次动作。只有首次批准才调整原不良数量和原来源计划。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ObjectNode command(MesOutsourceNgReverseCommand command) {
		checkRequest(command.requestId());
		require(command.reason() != null && command.reason().equals(command.reason().strip())
				&& !command.reason().isEmpty() && command.reason().length() <= 500, "请如实填写本次纠正理由");
		long capture = id(command.captureId());
		boolean first = command.action() == Action.APPLY;
		require(first == (command.applicationId() == null), "请选择原隔离或原待办申请");
		if (!first) {
			id(command.applicationId());
		}
		boolean reviewing = command.action() == Action.APPROVE || command.action() == Action.REJECT;
		require(permissions.hasPermission(reviewing ? REVIEW : APPLY), "当前账号没有本次隔离纠正权限");
		var scope = scope(true);
		require(store.ready(), "当前工厂尚未部署委外接续不良纠正保护");
		var body = json.createObjectNode().put("captureId", command.captureId())
				.put("action", command.action().name()).put("reason", command.reason());
		if (!first) {
			body.put("applicationId", command.applicationId());
		}
		try {
			var event = object(store.command(scope.tenant(), scope.factory(), scope.actor(), scope.account(),
					command.requestId(), body.toString()));
			if (event == null || !command.captureId().equals(event.path("captureId").asText())
					|| !command.requestId().equals(event.path("requestId").asText())
					|| !command.action().name().equals(event.path("action").asText()) || !event.has("replayed")) {
				throw new IllegalStateException("原件纠正回执不完整，请保留原号核对");
			}
			if (command.action() == Action.APPROVE && !event.path("replayed").asBoolean()) {
				accountForApproval(scope, event);
			}
			return enrichReceipt(scope, event);
		}
		catch (DataAccessException failure) {
			throw businessRefusal(failure);
		}
	}

	/** 原实物过账已锁原工单和派工，数量扣减、精确 PLAN 负回写及物理结果一起提交。 */
	private void accountForApproval(Scope scope, ObjectNode event) {
		long taskId = id(event.path("taskId").asText());
		long arrangeId = id(event.path("arrangeId").asText());
		long reportId = id(event.path("unqualifiedReportId").asText());
		long application = id(event.path("applicationId").asText());
		var task = tasks.selectById(taskId);
		var report = reports.selectById(reportId);
		String taskCode = event.path("taskCode").asText();
		require(task != null && report != null && Objects.equals(task.getTenantId(), scope.tenant())
				&& Objects.equals(report.getTenantId(), scope.tenant()) && scope.factory().equals(task.getFactoryCode())
				&& scope.factory().equals(report.getFactoryCode()) && taskCode.equals(task.getCode())
				&& taskCode.equals(report.getTaskCode()) && event.path("arrangeCode").asText().equals(report.getArrangeCode())
					&& report.getUnqualifiedNum() != null && report.getUnqualifiedNum().compareTo(BigDecimal.ONE) == 0,
				"原不良报告、实际派工或工单组织不一致，纠正已回滚");
		int taskCount = store.subtractTask(scope.tenant(), scope.factory(), taskId,
				new BigDecimal(event.path("taskBefore").asText()));
		int arrangeCount = store.subtractArrange(scope.tenant(), scope.factory(), arrangeId, taskCode,
				new BigDecimal(event.path("arrangeBefore").asText()));
		require(taskCount == 1 && arrangeCount == 1, "原派工或工单不良余额已变化，纠正已回滚");
		plan.reverseUnqualifiedExact(task, report, application);
	}

	private ObjectNode original(Scope scope, long capture) {
		var result = object(store.desk(scope.tenant(), scope.factory(), capture));
		require(result != null && Long.toString(capture).equals(result.path("captureId").asText()),
				"当前工厂未找到可核对的原接续隔离");
		boolean captured = permissions.hasPermission(CAPTURE)
				&& Long.toString(scope.actor()).equals(result.path("capturedActorId").asText());
		require(captured || permissions.hasPermission(VIEW, APPLY, REVIEW), "当前账号无权查阅该原隔离");
		return result;
	}

	/** 保留动作首次事实，同时补充读时的 PLAN 投递状态。 */
	private ObjectNode enrichReceipt(Scope scope, ObjectNode event) {
		boolean applied = "APPLY".equals(event.path("action").asText());
		event.put("actorCode", event.path(applied ? "applicantCode" : "reviewerCode").asText())
				.put("reason", event.path(applied ? "applyReason" : "decisionReason").asText())
				.put("recordedAt", event.path(applied ? "appliedAt" : "decidedAt").asText());
		if ("POSTED".equals(event.path("status").asText())) {
			var request = "UNQUALIFIED-REVERSE:" + event.path("unqualifiedReportId").asText() + ":"
					+ event.path("applicationId").asText();
			var state = store.planStatus(scope.tenant(), scope.factory(), event.path("taskCode").asText(), request);
			event.put("inputStockId", event.path("originalStockId").asText())
					.put("restoreInflowId", event.path("restoreFlowId").asText())
					.put("planStatus", state == null ? "NOT_APPLICABLE" : state);
		}
		return inScope(event, scope);
	}

	private ObjectNode inScope(ObjectNode value, Scope scope) {
		return value.put("tenantId", Long.toString(scope.tenant())).put("factoryCode", scope.factory());
	}

	private ObjectNode object(String content) {
		if (content == null) {
			return null;
		}
		try {
			if (json.readTree(content) instanceof ObjectNode value) {
				return value;
			}
		}
		catch (JsonProcessingException failure) {
			throw new IllegalStateException("原件纠正回执无法核对", failure);
		}
		throw new IllegalStateException("原件纠正回执缺少有效对象");
	}

	private Scope scope(boolean write) {
		String factory = factories.require(write ? "write" : "read");
		var user = SecurityUtils.getUser();
		String account = user.getUsername();
		require(account != null && !account.isBlank() && account.length() <= 100, "未核对到办理人的实际账号");
		return new Scope(TenantContextHolder.getTenantId(), factory, user.getId(), account);
	}

	private long id(String value) {
		require(value != null && value.matches("[1-9][0-9]{0,18}"), "原隔离或原申请主键无效");
		try {
			return Long.parseLong(value);
		}
		catch (NumberFormatException failure) {
			throw new Rejected("原隔离或原申请主键超出有效范围");
		}
	}

	private void checkRequest(String value) {
		require(value != null && value.matches("[A-Za-z0-9_-]{8,100}"), "请输入本次动作的原始请求号");
	}

	/** 限定只向客户端传达本业务明确拒绝；锁争用、连接异常和未知结果保留原号。 */
	private RuntimeException businessRefusal(DataAccessException failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException error && "23514".equals(error.getSQLState())) {
				String first = Objects.toString(error.getMessage(), "").lines().findFirst().orElse("");
				int start = first.indexOf("527 ");
				if (start >= 0) {
					return new Refused(first.substring(start + 4));
				}
			}
		}
		return failure;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new Rejected(message);
		}
	}

	/** 当前认证账号的真实租户和实际授权工厂。 */
	private record Scope(long tenant, String factory, long actor, String account) {
	}

	/** 未受理并已回滚的业务决定，可安全向端上返回明确拒绝。 */
	public static final class Rejected extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private Rejected(String message) {
			super(message);
		}
	}

	/** 已由数据库明确拦截并回滚的本次动作，终端可重新选择后续处理。 */
	public static final class Refused extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private Refused(String message) {
			super(message);
		}
	}

}
