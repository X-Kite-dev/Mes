package com.kitex.mom.mes.controller;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Capture;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Evidence;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Result;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Entry;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Preparation;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Resolution;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Submit;
import com.kitex.mom.mes.dto.MesMoldRunDTO.View;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.service.impl.MesMoldCycleService;
import com.kitex.mom.mes.service.impl.MesMoldRunService;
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

import java.util.List;

/** 模穴报工准备、原生产段查询及工站和移动端实名提交入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesMoldRun")
@Tag(name = "模穴报工")
public class MesMoldRunController {

	private static final String READ = "@pms.hasPermission('mesTaskArrange:show','mesTaskReport:show',"
			+ "'mesTaskReport:report','mesStationPass:report')";

	private static final String REPORT = "@pms.hasPermission('mesTaskReport:report','mesStationPass:report')";

	private final MesMoldRunService service;
	private final MesMoldCycleService cycles;

	/** 当前实际派工只读取入口资格，详细回执及报工准备在打开后独立读取。 */
	@GetMapping("/arrangements/{arrangeId}/entry")
	@PreAuthorize(READ)
	@Operation(summary = "读取本派工模穴报工和历史入口资格")
	public R<Entry> entry(@PathVariable String arrangeId, @RequestParam MesReportChannelEnum channel) {
		return R.ok(service.entry(arrangeId, channel));
	}

	/** 操作者沿本人当前派工核对实际在机模具及原工程模穴。 */
	@GetMapping("/arrangements/{arrangeId}/prepare")
	@PreAuthorize(REPORT)
	@Operation(summary = "读取实际在机模具及原工程模穴")
	public R<Preparation> prepare(@PathVariable String arrangeId, @RequestParam MesReportChannelEnum channel) {
		return R.ok(service.prepare(arrangeId, channel));
	}

	/** 按原派工读取最近生产段及原良品账当前状态。 */
	@GetMapping("/arrangements/{arrangeId}/recent")
	@PreAuthorize(READ)
	@Operation(summary = "读取派工最近模穴报工记录")
	public R<List<View>> recent(@PathVariable String arrangeId) {
		return R.ok(service.recent(arrangeId));
	}

	/** 稳定的生产段编号用于从原派工定位更早的现场和报工凭证。 */
	@GetMapping("/arrangements/{arrangeId}/by-run")
	@PreAuthorize(READ)
	@Operation(summary = "按实际生产段编号查询原段")
	public R<View> byRun(@PathVariable String arrangeId, @RequestParam String runCode) {
		return R.ok(service.receiptByRun(arrangeId, runCode));
	}

	/** 受信 IoT 原号只登记测量证据；终端不能调用此入口代设备写入。 */
	@PostMapping("/internal/cycle-capture")
	@Inner
	@Operation(summary = "接收生产段原设备模次")
	public R<Result> captureCycles(@RequestBody Capture event) {
		try {
			return R.ok(new Result(cycles.capture(event), null));
		}
		catch (CheckedException rejected) {
			return R.ok(new Result(null, rejected.getMessage()));
		}
	}

	/** 当前作业员按精确段号读取本派工能使用的设备计量。 */
	@GetMapping("/arrangements/{arrangeId}/device-cycles")
	@PreAuthorize(REPORT)
	@Operation(summary = "读取本派工生产段的设备模次")
	public R<Evidence> deviceCycles(@PathVariable String arrangeId, @RequestParam String runCode,
			@RequestParam MesReportChannelEnum channel) {
		return R.ok(service.deviceCycles(arrangeId, runCode, channel));
	}

	/** 未收到提交响应时按原请求查询，返回空值表示本次查询时还未看到成功记录。 */
	@GetMapping("/receipts/{requestId}")
	@PreAuthorize(READ)
	@Operation(summary = "按原请求号查模穴报工原回执")
	public R<View> receipt(@PathVariable String requestId) {
		return R.ok(service.receipt(requestId));
	}

	/** Web 和 PAD 由已获工站报工权限的当前用户提交。 */
	@PostMapping("/arrangements/{arrangeId}/station")
	@PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
	@Operation(summary = "工站逐穴报工")
	public R<View> station(@PathVariable String arrangeId, @RequestBody Submit command) {
		return submit(arrangeId, command, MesReportChannelEnum.STATION);
	}

	/** PDA 以移动端原报工权限提交，渠道由服务端认定。 */
	@PostMapping("/arrangements/{arrangeId}/mobile")
	@PreAuthorize("@pms.hasPermission('mesStationPass:report')")
	@Operation(summary = "PDA 逐穴报工")
	public R<View> mobile(@PathVariable String arrangeId, @RequestBody Submit command) {
		return submit(arrangeId, command, MesReportChannelEnum.MOBILE);
	}

	/** 在工站原权限下封存未受理的原号；已入账时返回原回执。 */
	@PostMapping("/arrangements/{arrangeId}/station/cancel")
	@PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
	@Operation(summary = "撤回未入账的工站模穴报工原号")
	public R<Resolution> cancelStation(@PathVariable String arrangeId, @RequestBody Submit command) {
		return R.ok(service.cancel(arrangeId, command, MesReportChannelEnum.STATION));
	}

	/** 在移动端原权限下封存未受理的原号；已入账时返回原回执。 */
	@PostMapping("/arrangements/{arrangeId}/mobile/cancel")
	@PreAuthorize("@pms.hasPermission('mesStationPass:report')")
	@Operation(summary = "撤回未入账的 PDA 模穴报工原号")
	public R<Resolution> cancelMobile(@PathVariable String arrangeId, @RequestBody Submit command) {
		return R.ok(service.cancel(arrangeId, command, MesReportChannelEnum.MOBILE));
	}

	/** 只有明确由原业务事务拒绝才返回业务失败；事务响应未知由终端按原号恢复。 */
	private R<View> submit(String arrangeId, Submit command, MesReportChannelEnum channel) {
		try {
			return R.ok(service.submit(arrangeId, command, channel));
		}
		catch (CheckedException rejected) {
			return R.failed(rejected.getMessage());
		}
	}
}
