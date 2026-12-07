package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsReworkBatchReportMembersDTO.View;
import com.kitex.mom.qms.service.impl.QmsReworkBatchReportMembersService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 工序检验批返工原完工的只读成员查询。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/rework-batch-members")
@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mesTask:show') and @pms.hasPermission('mesTaskReport:show')")
public class QmsReworkBatchReportMembersController {

	private final QmsReworkBatchReportMembersService service;

	/**
	 * @param taskId 实际返工工单主键
	 * @param requestId 原完工请求号
	 * @param page 当前页码，从 1 起算
	 * @param size 每页最多返回的成员笔数，范围 1 至 100
	 * @return 该完工的核实状态和成员页
	 */
	@GetMapping("/procedure")
	public R<View> procedure(@RequestParam("taskId") Long taskId, @RequestParam("requestId") String requestId,
				@RequestParam(name = "page", defaultValue = "1") int page, @RequestParam(name = "size", defaultValue = "20") int size) {
		return R.ok(service.read(taskId, requestId, page, size));
	}
}
