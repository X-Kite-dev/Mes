package com.kitex.mom.mes.controller;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkIssueDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkIssueDTO.View;
import com.kitex.mom.mes.service.MesTaskService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 按正式工单原号办理批返工下达，实际工厂与原实物由工单服务核对。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/{id}/batch-rework-issue")
public class MesBatchReworkIssueController {

	private final MesTaskService service;

	/** 查当前下达资格，提供原动作号时只查该次永久回执。 */
	@GetMapping
	@PreAuthorize("@pms.hasPermission('mesTask:show')")
	@Operation(summary = "核对批返工当前下达资格或原回执")
	public R<View> read(@PathVariable long id, @RequestParam(required = false) String actionId) {
		return R.ok(service.readBatchIssue(id, actionId));
	}

	/** 同时提交原件占用和正常工单下达。事务结果未知时以同一原动作回查。 */
	@PostMapping(consumes = "application/json")
	@PreAuthorize("@pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTask:issue')")
	@Operation(summary = "按已批准的实物接收与执行方案下达返工工单")
	public R<View> issue(@PathVariable long id, @RequestBody Command command) {
		try {
			return R.ok(service.issueBatch(id, command));
		} catch (CheckedException rejected) {
			return reject(command, rejected.getMessage(), rejected);
		} catch (DataAccessException failure) {
			if (failure.getMostSpecificCause() instanceof PSQLException pg && "P0001".equals(pg.getSQLState())
					&& pg.getServerErrorMessage() != null) {
				return reject(command, pg.getServerErrorMessage().getMessage(), failure);
			}
			throw failure;
		}
	}

	/** 只把可按原动作确认的业务拒绝送入客户端明确拒绝分支。 */
	private R<View> reject(Command command, String message, RuntimeException failure) {
		String actionId = command == null ? null : command.actionId();
		if (message == null || message.isBlank() || message.length() > 500 || actionId == null
				|| !actionId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
			throw failure;
		}
		return R.failed("下达未受理。" + message + "。动作号 " + actionId);
	}
}
