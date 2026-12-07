package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesBatchReworkFinishDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkFinishDTO.View;
import com.kitex.mom.mes.service.MesTaskArrangeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 查询实际生产完工凭证，或由原派工员工结束已全部报工的数量批返工。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesTask/arrange/{id}/batch-rework-finish")
public class MesBatchReworkFinishController {

	private static final String SHOW = "@pms.hasPermission('mesTaskArrange:show')";
	private static final String FINISH = "@pms.hasPermission('mesProduceTask:finish')";

	private final MesTaskArrangeService service;

	/** 按同厂原派工读取未报余额、当前资格或指定原号的正式完工。 */
	@GetMapping
	@PreAuthorize(SHOW)
	@Operation(summary = "查询数量批返工完工资格和原回执")
	public R<View> read(@PathVariable long id, @RequestParam(required = false) String actionId) {
		return R.ok(service.readBatchFinish(id, actionId));
	}

	/** 沿原开工和全部实际报工产出办理工位完工。 */
	@PostMapping(consumes = "application/json")
	@PreAuthorize(SHOW + " and " + FINISH)
	@Operation(summary = "原工位提交批返工实际完工")
	public R<View> finish(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "批返工完工", () -> service.finishBatch(id, raw, false));
	}

	/** 移动终端使用同一原派工、实物份额及正式完工流程。 */
	@PostMapping(value = "/mobile", consumes = "application/json")
	@PreAuthorize(SHOW + " and " + FINISH)
	@Operation(summary = "按派工冻结策略完成批返工")
	public R<View> finishMobile(@PathVariable long id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					required = true, content = @Content(schema = @Schema(implementation = Command.class)))
			@RequestBody String raw) {
		return MesBatchReworkCommandResponse.execute(raw, "批返工完工", () -> service.finishBatch(id, raw, true));
	}
}
