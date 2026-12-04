package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.service.impl.MesReportInboundLedgerReader;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 报工纠正岗位沿同一生产原件核查成品入库来源。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/report-reverse")
public class MesReportInboundLedgerController {

	private final MesReportInboundLedgerReader reader;

	/** 每页二十笔，按原分配主键倒序，数量与原报工同单位。 */
	@GetMapping("/inbound/{reportId}")
	@PreAuthorize("@pms.hasPermission('mesTaskReportReverse:apply')")
	@Operation(summary = "按原报工核查入库申请和剩余占用")
	public R<MesReportInboundLedger> inbound(@PathVariable Long reportId, @RequestParam(defaultValue = "1") int page) {
		return R.ok(reader.read(reportId, page));
	}
}
