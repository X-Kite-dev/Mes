package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.PageView;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.RunRequest;
import com.kitex.mom.qms.dto.QmsFirstPassReportDTO.RunView;
import com.kitex.mom.qms.service.impl.QmsFirstPassReportService;
import com.kitex.mom.qms.service.impl.QmsFirstPassReportService.PageRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/** 同物料工序大批量报表，提交与回读均沿原报工和工序检验权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/first-pass/cohort/reported-output/product/runs")
@PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('mesTaskReport:show')")
public class QmsFirstPassReportController {

	private final QmsFirstPassReportService reports;

	/** 提交或用原请求 UUID 恢复本人报表回执。 */
	@PostMapping
	public R<RunView> enqueue(@RequestBody RunRequest request) {
		return R.ok(reports.enqueue(request));
	}

	/** 从当前实际工厂恢复最近的报表请求。 */
	@GetMapping
	public R<List<RunView>> recent() {
		return R.ok(reports.recent());
	}

	/** 查看原请求进度及同一次计算的完整汇总。 */
	@GetMapping("/{id}")
	public R<RunView> view(@PathVariable String id) {
		return R.ok(reports.view(id));
	}

	/** 只在已完成的固定快照内按单位、受理日、班线及原节点翻页。 */
	@GetMapping("/{id}/rows")
	public R<PageView<?>> rows(@PathVariable String id, @RequestParam String kind,
				@RequestParam(required = false) String unit,
				@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day,
				@RequestParam(required = false) String dimension, @RequestParam(required = false) String shiftCode,
				@RequestParam(required = false) String lineCode, @RequestParam(required = false) String lineId,
				@RequestParam(required = false) String orderCode, @RequestParam(required = false) String routeNodeCode,
				@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "25") int size) {
		return R.ok(reports.page(id, new PageRequest(kind, unit, day, dimension, shiftCode, lineCode, lineId, orderCode, routeNodeCode,
					page, size)));
	}
}
