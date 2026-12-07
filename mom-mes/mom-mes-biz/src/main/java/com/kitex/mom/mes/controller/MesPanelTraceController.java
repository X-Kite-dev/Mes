package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Continuation;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Detail;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Search;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ExecutionTrace;
import com.kitex.mom.mes.service.impl.MesPanelTraceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 三端共用的真实母板、子板与原拆板追溯入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesPhysicalTransform/trace/panels")
@PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_view')")
@Tag(name = "拼板追溯")
public class MesPanelTraceController {

	private final MesPanelTraceService service;

	/** 按完整扫描码列出本厂真实原采集候选。 */
	@GetMapping
	@Operation(summary = "按母板或子板扫码查原采集")
	public R<Search> find(@RequestParam String scanCode, @RequestParam(defaultValue = "1") int page) {
		return R.ok(service.search(scanCode, page));
	}

	/** 查看已选原母板的各板位与原生产来源；子板定位须与该母板关联。 */
	@GetMapping("/{surveyId}")
	@Operation(summary = "查看原母板与各板位的真实拆板结果")
	public R<Detail> detail(@PathVariable String surveyId, @RequestParam(required = false) String outputId) {
		return R.ok(service.detail(surveyId, outputId));
	}

	/** 只读展开板位所归属拆板轮次的原单及全部实际来源分配。 */
	@GetMapping("/{surveyId}/executions/{executionId}")
	@Operation(summary = "查看拆板轮次及原投入产出流水")
	public R<ExecutionTrace> round(@PathVariable String surveyId, @PathVariable String executionId) {
		return R.ok(service.round(surveyId, executionId));
	}

	/** 查看已选实际子板的原质量验放与续站、冲销实物履历。 */
	@GetMapping("/{surveyId}/outputs/{outputId}/continuation")
	@Operation(summary = "查看指定子板的验放和续站库存凭证")
	public R<Continuation> continuation(@PathVariable String surveyId, @PathVariable String outputId,
			@RequestParam(defaultValue = "1") int page) {
		return R.ok(service.continuation(surveyId, outputId, page));
	}
}
