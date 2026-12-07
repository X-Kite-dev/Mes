package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsTerminalFinalQualityDTO.View;
import com.kitex.mom.qms.service.impl.QmsTerminalFinalQualityService;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/** 同一工单、冻结末序和报工期间的最终实物质量只读查询。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/terminal-final-quality")
@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mesTask:show')")
public class QmsTerminalFinalQualityController {

	private final QmsTerminalFinalQualityService service;

	/**
	 * @param orderCode 当前授权工厂的精确工单编码
	 * @param orderId 可选的原工单主键文本，供来自原单的入口校验
	 * @param reportedFrom 本地报工受理期间起点
	 * @param reportedTo 本地报工受理期间不含终点
	 * @return 最终质量、原报工及可核独立库存凭证
	 */
	@Operation(summary = "核对末序最终实物质量", description = "按原工单、唯一冻结末序和半开报工受理期间读取终局质量。")
	@GetMapping
	public R<View> inspect(@RequestParam String orderCode, @RequestParam(required = false) String orderId,
				@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime reportedFrom,
				@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime reportedTo) {
		return R.ok(service.inspect(orderCode, orderId, reportedFrom, reportedTo));
	}
}
