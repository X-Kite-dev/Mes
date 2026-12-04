package com.kitex.mom.mes.controller;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesReworkMaterialCommand;
import com.kitex.mom.mes.service.impl.MesReworkMaterialPlanService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 按真实返工工单办理执行方案提报、异岗复核及原请求回查。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesReworkMaterialPlan")
@Tag(name = "返工执行方案", description = "双人复核返工用料、原节点执行依据和跨工单时间口径")
public class MesReworkMaterialPlanController {
    private final MesReworkMaterialPlanService service;

    @GetMapping("/{taskId}")
    @PreAuthorize("@pms.hasPermission('mesTask:show','mesTask:reworkMaterial:propose','mesTask:reworkMaterial:review')")
    @Operation(summary = "查询返工执行方案上下文",
            description = "返回原冻结BOM候选、当前批准版、时间口径及分页复核履历")
    public R<?> context(@PathVariable Long taskId, @RequestParam(defaultValue = "1") long page) {
        return R.ok(service.context(taskId, page));
    }

	/**
	 * 回查当前经办人在这张批返工工单上的正式操作。请求未受理时返回空，便于原号续办。
	 */
	@GetMapping("/{taskId}/operation/{requestId}")
	@PreAuthorize("@pms.hasPermission('mesTask:reworkMaterial:propose','mesTask:reworkMaterial:review')")
	@Operation(summary = "按原请求号回查本人批返工执行方案操作")
	public R<?> operationReceipt(@PathVariable Long taskId, @PathVariable String requestId) {
		return R.ok(service.operationReceipt(taskId, requestId));
	}

	/** 车间从实际工单回查本次接收的方案准备状态，无需读取工程审批表单。 */
	@GetMapping("/{taskId}/batch-readiness")
	@PreAuthorize("@pms.hasPermission('mesTask:show')")
	@Operation(summary = "核对批返工实物和当前执行方案")
	public R<?> batchReadiness(@PathVariable Long taskId) {
		return R.ok(service.batchReadiness(taskId));
	}

    @GetMapping("/evidence/{planId}")
    @PreAuthorize("@pms.hasPermission('mesTask:show','mesTask:reworkMaterial:propose','mesTask:reworkMaterial:review')")
    @Operation(summary = "查询返工执行方案完整证据",
            description = "返回方案原始依据、执行准备快照和不可变操作回执")
    public R<?> evidence(@PathVariable Long planId) {
        return R.ok(service.evidence(planId));
    }

	/**
	 * 执行返工方案操作。启用批返工回执时，事务回滚的明确业务拒绝带原请求号，
	 * 无法确定是否提交的异常由原请求查询恢复。
	 */
	@PostMapping("/{operation}")
	@PreAuthorize("@pms.hasPermission(#operation == 'PROPOSE' || #operation == 'SUPPLEMENT' || #operation == 'WITHDRAW' ? 'mesTask:reworkMaterial:propose' : 'mesTask:reworkMaterial:review')")
	@Operation(summary = "执行返工方案编制或复核动作",
			description = "支持提案、追加、批准、驳回和撤回。同请求号沿用原载荷恢复")
	public R<?> execute(@PathVariable String operation, @RequestBody MesReworkMaterialCommand command,
			@RequestParam(defaultValue = "false") boolean batchReceipt) {
		command.setOperation(operation);
		try {
			return R.ok(service.execute(command));
		} catch (CheckedException rejected) {
			return rejectBatchRequest(command, batchReceipt, rejected.getMessage(), rejected);
		} catch (DataAccessException failure) {
			if (failure.getMostSpecificCause() instanceof PSQLException pg && "P0001".equals(pg.getSQLState())
					&& pg.getServerErrorMessage() != null) {
				return rejectBatchRequest(command, batchReceipt, pg.getServerErrorMessage().getMessage(), failure);
			}
			throw failure;
		}
	}

	/** 只为明确拒绝返回可与原请求核对的响应，其他异常保留既有异常处理。 */
	private R<?> rejectBatchRequest(MesReworkMaterialCommand command, boolean batchReceipt,
			String message, RuntimeException cause) {
		String requestId = command.getRequestId();
		if (!batchReceipt || requestId == null || !requestId.matches("[A-Za-z0-9_-]{16,64}")
				|| message == null || message.isBlank() || message.length() > 500) {
			throw cause;
		}
		return R.failed("方案未受理。" + message + "。请求号 " + requestId);
	}
}
