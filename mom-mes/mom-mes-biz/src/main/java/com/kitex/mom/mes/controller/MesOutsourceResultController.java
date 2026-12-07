package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Board;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Command;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Reply;
import com.kitex.mom.mes.service.impl.MesOutsourceResultService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 原委外工序的实绩确认与冲销办理。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesOutsource/production")
@Tag(name = "委外生产实绩")
public class MesOutsourceResultController {

	private final MesOutsourceResultService service;

	/**
	 * @param operationCode 当前工厂的实际工序任务号
	 * @return 原工序的有效量、实际后继及原件凭证
	 */
	@GetMapping("/operations/{operationCode}")
	@Operation(summary = "委外工序有效实绩与原样回执")
	@PreAuthorize("@pms.hasPermission('mes_materialReceipt_view', 'mes_materialReceipt_receive', "
			+ "'mesTaskReportReverse:view', 'mesTaskReportReverse:apply', 'mesTaskReportReverse:review')")
	public R<Board> board(@PathVariable("operationCode") String operationCode) {
		return R.ok(service.board(operationCode));
	}

	/**
	 * @param command 原签收的实际确认或冲销动作，按动作复核权限
	 * @return 实际动作凭证或已经永久封存的未受理回执
	 */
	@PostMapping("/actions")
	@Operation(summary = "确认委外实绩或办理冲销")
	@PreAuthorize("@pms.hasPermission('mesTaskReport:report', 'mesStationPass:report', "
			+ "'mesTaskReportReverse:apply', 'mesTaskReportReverse:review')")
	public R<Reply> apply(@RequestBody Command command) {
		return R.ok(service.apply(command));
	}
}
