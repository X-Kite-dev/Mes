package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBindingFinishedReports;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.service.impl.MesBindingFinishedReportReader;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 报工查看岗按所选外码占用追溯原件，业务范围由服务端按原工单及内部 SN 核定。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesIdentifierBinding/{bindingId}/finished-reports")
@PreAuthorize("@pms.hasPermission('mesTaskReport:show')")
public class MesBindingFinishedReportController {

	private final MesBindingFinishedReportReader reader;

	/** 查看原件的末序逐件报工，含冲销历史。 */
	@GetMapping
	@Operation(summary = "查看占用实例对应产品的末序报工")
	public R<MesBindingFinishedReports> reports(@PathVariable long bindingId, @RequestParam(defaultValue = "1") int page) {
		return R.ok(reader.read(bindingId, page));
	}

	/** 查询所选末序报工的原入库分配与红冲释放余额。 */
	@GetMapping("/{reportId}/inbound")
	@Operation(summary = "核对原件所选报工的入库申请")
	public R<MesReportInboundLedger> inbound(@PathVariable long bindingId, @PathVariable long reportId,
			@RequestParam(defaultValue = "1") int page) {
		return R.ok(reader.inbound(bindingId, reportId, page));
	}
}
