package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.Context;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.Evidence;
import com.kitex.mom.mes.dto.MesWipHistoryDTO.View;
import com.kitex.mom.mes.service.impl.MesWipHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** 在制余额趋势与记账原件的只读入口，沿用线边及转运两域的查看权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesWipResidence/history")
@PreAuthorize("@pms.hasPermission('mes_wipResidence_view') and @pms.hasPermission('mes_wipTransfer_view')")
public class MesWipHistoryController {

	private final MesWipHistoryService service;

	/** 查询历史开账日和当前统计日期范围。 */
	@GetMapping("/context")
	public R<Context> context() {
		return R.ok(service.context());
	}

	/** 查询期间逐日余额及平均日末在制。 */
	@GetMapping
	public R<View> view(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
			@RequestParam(required = false) String materialCode) {
		return R.ok(service.view(from, to, materialCode));
	}

	/** 查询指定日、物料和单位的实际变动。空物料或单位代表原账缺口。 */
	@GetMapping("/evidence")
	public R<Evidence> evidence(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day,
			@RequestParam(defaultValue = "") String materialCode, @RequestParam(defaultValue = "") String unit,
			@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
		return R.ok(service.evidence(day, materialCode, unit, page, size));
	}
}
