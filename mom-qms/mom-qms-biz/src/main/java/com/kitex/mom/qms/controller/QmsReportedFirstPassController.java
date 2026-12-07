package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.ProductView;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.View;
import com.kitex.mom.qms.service.impl.QmsReportedFirstPassService;

import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/** 生产原报工期间的首判总体查询，须同时具备报工与检验查看权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/first-pass/cohort/reported-output")
@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mesTaskReport:show')")
public class QmsReportedFirstPassController {

	private final QmsReportedFirstPassService service;

	/**
	 * @param orderCode 当前工厂精确原工单编码
	 * @param routeNodeCode 所选冻结稳定节点
	 * @param reportedFrom 半开报工窗口的本地整秒起点
	 * @param reportedTo 半开报工窗口的本地整秒终点
	 * @return 原报工总体及其分项核实状态
	 */
	@GetMapping
	public R<View> inspect(@RequestParam String orderCode, @RequestParam String routeNodeCode,
				@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime reportedFrom,
				@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime reportedTo) {
		return R.ok(service.inspect(orderCode, routeNodeCode, reportedFrom, reportedTo));
	}

	/**
	 * @param productCode 当前工厂精确的原工单产品编码
	 * @param processCode 工单工艺冻结的主工序编码
	 * @param reportedFrom 半开报工窗口的本地整秒起点
	 * @param reportedTo 半开报工窗口的本地整秒终点
	 * @return 按冻结单位及受理日统计的跨工单首判和同范围原单
	 */
	@GetMapping("/product")
	public R<ProductView> inspectProduct(@RequestParam String productCode, @RequestParam String processCode,
				@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime reportedFrom,
				@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime reportedTo) {
		return R.ok(service.inspectProduct(productCode, processCode, reportedFrom, reportedTo));
	}
}
