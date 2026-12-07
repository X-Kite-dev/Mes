package com.kitex.mom.mes.controller;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Batch;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Command;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Desk;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Entry;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Profile;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.ProfileEdit;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Receipt;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.service.impl.MesFurnaceBatchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 原派工下的炉批操作、发布配置及原号恢复。 */
@RestController
@RequestMapping("/mesFurnaceBatch")
@RequiredArgsConstructor
@Tag(name = "炉批作业")
public class MesFurnaceBatchController {

	private static final String READ = "@pms.hasPermission('mesTaskArrange:show','mesTaskReport:show',"
			+ "'mesTaskReport:report','mesStationPass:report','mesExecutionTemplate:publish')";

	private final MesFurnaceBatchService service;

	/** 查询当前派工的炉批操作、原单历史和规则配置入口资格。 */
	@GetMapping("/arrangements/{arrangeId}/entry")
	@PreAuthorize(READ)
	@Operation(summary = "查询原派工的炉批入口资格")
	public R<Entry> entry(@PathVariable String arrangeId, @RequestParam MesReportChannelEnum channel) {
		return R.ok(service.entry(arrangeId, channel));
	}

	/** 读实际设备当前炉批、原派工候选和历史索引。 */
	@GetMapping("/arrangements/{arrangeId}/desk")
	@PreAuthorize(READ)
	@Operation(summary = "查询原派工的炉批工作台")
	public R<Desk> desk(@PathVariable String arrangeId, @RequestParam MesReportChannelEnum channel) {
		return R.ok(service.desk(arrangeId, channel));
	}

	/** 按原炉批读取当前状态及原报工。 */
	@GetMapping("/batches/{batchId}")
	@PreAuthorize(READ)
	@Operation(summary = "回读炉批和成员原凭证")
	public R<Batch> batch(@PathVariable String batchId) {
		return R.ok(service.batch(batchId));
	}

	/** 同一组织和操作员按原号确定是否已受理。 */
	@GetMapping("/receipts/{requestId}")
	@PreAuthorize(READ)
	@Operation(summary = "查原炉批动作回执")
	public R<Receipt> receipt(@PathVariable String requestId) {
		return R.ok(service.receipt(requestId));
	}

	/** 工艺发布岗位可用原派工的实际资源发布新的炉批规则版本。 */
	@PostMapping("/arrangements/{arrangeId}/profile")
	@PreAuthorize("@pms.hasPermission('mesExecutionTemplate:publish')")
	@Operation(summary = "发布原工艺节点的炉批规则")
	public R<Profile> profile(@PathVariable String arrangeId, @RequestBody ProfileEdit edit) {
		try {
			return R.ok(service.publishProfile(arrangeId, edit));
		}
		catch (CheckedException rejection) {
			return R.failed(rejection.getMessage());
		}
	}

	/** Web、工站沿已有实名工站报工权限提交。 */
	@PostMapping("/arrangements/{arrangeId}/actions/station")
	@PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
	@Operation(summary = "办理工站炉批作业")
	public R<Receipt> station(@PathVariable String arrangeId, @RequestBody Command command) {
		return apply(arrangeId, command, MesReportChannelEnum.STATION);
	}

	/** PDA 独立校验真实移动报工权限，终端不能自报渠道。 */
	@PostMapping("/arrangements/{arrangeId}/actions/mobile")
	@PreAuthorize("@pms.hasPermission('mesStationPass:report')")
	@Operation(summary = "办理 PDA 炉批作业")
	public R<Receipt> mobile(@PathVariable String arrangeId, @RequestBody Command command) {
		return apply(arrangeId, command, MesReportChannelEnum.MOBILE);
	}

	private R<Receipt> apply(String arrangeId, Command command, MesReportChannelEnum channel) {
		try {
			return R.ok(service.apply(arrangeId, command, channel));
		}
		catch (CheckedException rejection) {
			return R.failed(rejection.getMessage());
		}
	}
}
