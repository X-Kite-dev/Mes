package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.inspection.QmsOperationInspection;
import com.kitex.mom.qms.service.impl.QmsOperationInspectionQuery;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 按生产工序来源查看原检验任务的当前判定、处置与检验依据。 */
@RestController
@RequestMapping("/inspection/procedure")
@RequiredArgsConstructor
public class QmsOperationInspectionController {

	private final QmsOperationInspectionQuery inspections;

	/** 工序任务号、生产工单和报检来源均须与原质检任务一致。 */
	@GetMapping("/production-source")
	@PreAuthorize("@pms.hasPermission('procedureTask:show')")
	@Operation(summary = "按生产工序核对原检验任务")
	public R<QmsOperationInspection.View> read(@Valid @ModelAttribute QmsOperationInspection.Query query) {
		return R.ok(inspections.read(query));
	}
}
