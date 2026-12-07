package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesOutsourceReportSourceDTO;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Board;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Command;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Reply;
import com.kitex.mom.mes.service.impl.MesOutsourceReportInput;
import com.kitex.mom.mes.service.impl.MesOutsourceTransferService;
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

/** 从原工序办理委外原件的实际转序。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesOutsource/transfer")
@Tag(name = "委外实物转序")
public class MesOutsourceTransferController {

	private final MesOutsourceTransferService service;
	private final MesOutsourceReportInput reportInput;

	/**
	 * @param operationCode 实际委外工序任务号
	 * @return 当前原件、直接后继派工及真实交接账
	 */
	@GetMapping("/operations/{operationCode}")
	@Operation(summary = "委外原件和冻结后继交接台账")
	@PreAuthorize("@pms.hasPermission('mes_wipTransfer_view', 'mes_wipTransfer_dispatch', 'mes_wipTransfer_receive', "
			+ "'mes_wipTransfer_request_return', 'mes_wipTransfer_receive_return')")
	public R<Board> board(@PathVariable("operationCode") String operationCode) {
		return R.ok(service.board(operationCode));
	}

	/**
	 * @param arrangeCode 当前授权工厂的实际派工号
	 * @return 已在该派工实际工位签收且当前未耗用的委外原件
	 */
	@GetMapping("/arrangements/{arrangeCode}/report-sources")
	@Operation(summary = "后继派工的实际委外报工原件候选")
	@PreAuthorize("@pms.hasPermission('mesStationPass:report', 'mesTaskReport:report', 'mesTaskReport:unqualified', "
			+ "'mesTaskReport:ngCapture', 'mesTaskArrange:show', 'mes_wipTransfer_view')")
	public R<MesOutsourceReportSourceDTO.Board> reportSources(@PathVariable("arrangeCode") String arrangeCode) {
		return R.ok(reportInput.board(arrangeCode));
	}

	/**
	 * @param command 实际复扫、发出目标或原流转凭证；按具体动作再核对应岗位权限
	 * @return 按原号登记的业务凭证或确定的未成交回执
	 */
	@PostMapping("/actions")
	@Operation(summary = "实物发出、签收或原路退回")
	@PreAuthorize("@pms.hasPermission('mes_wipTransfer_dispatch', 'mes_wipTransfer_receive', "
			+ "'mes_wipTransfer_request_return', 'mes_wipTransfer_receive_return')")
	public R<Reply> apply(@RequestBody Command command) {
		return R.ok(service.apply(command));
	}
}
