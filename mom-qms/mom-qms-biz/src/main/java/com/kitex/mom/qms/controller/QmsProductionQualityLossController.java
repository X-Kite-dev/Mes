package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Kind;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Scope;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.View;
import com.kitex.mom.qms.service.impl.QmsProductionQualityLossService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** 访问生产质量各阶段的原件，沿现有检验、生产报工和不合格品读取权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/quality-loss")
@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('bad:show')")
public class QmsProductionQualityLossController {

	private final QmsProductionQualityLossService service;

	/**
	 * 按实际工厂、发生日期及可选原编码查询。汇总使用完整范围，明细按同一过滤条件分页。
	 *
	 * @return 已核实的阶段净量、趋势、原因和当前页原件
	 */
	@GetMapping
	public R<View> view(
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
			@RequestParam(required = false) String orderCode,
			@RequestParam(required = false) String operationCode,
			@RequestParam(required = false) String shiftCode,
			@RequestParam(required = false) Kind kind,
			@RequestParam(required = false) String reasonCode,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate occurredDay,
			@RequestParam(required = false) String unit,
			@RequestParam(required = false) Boolean unclassified,
			@RequestParam(defaultValue = "1") int page,
			@RequestParam(defaultValue = "20") int size) {
		return R.ok(service.view(new Scope(from, to, orderCode, operationCode, shiftCode, kind, reasonCode, occurredDay, unit, unclassified),
					page, size));
	}
}
