package com.kitex.mom.mes.controller;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Command;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.CrewLedgerRow;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.CrewOption;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Page;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Receipt;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Workbench;
import com.kitex.mom.mes.service.impl.MesCrewLaborService;
import com.kitex.mom.mes.service.impl.MesLaborService;
import io.swagger.v3.oas.annotations.tags.Tag;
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

/** 从实际派工办理准备并核对班组人员工时。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/labor-entry")
@Tag(name = "班组工时")
public class MesCrewLaborController {

	private static final String READ = "@pms.hasPermission('mesTaskArrange:show','mesLabor:submit','mesLabor:review')";
	private static final String OPERATE = "@pms.hasPermission('mesLabor:submit','mesLabor:review')";
	private static final String REVIEW = "@pms.hasPermission('mesLabor:review')";

	private final MesCrewLaborService crewLabor;
	private final MesLaborService labor;

	/** 回读真实派工、准备及加工来源和分岗可见的个人申报。 */
	@GetMapping("/dispatches/{arrangeId}/workbench")
	@PreAuthorize(READ)
	public R<Workbench> workbench(@PathVariable String arrangeId,
			@RequestParam(defaultValue = "1") long sourcePage, @RequestParam(defaultValue = "1") long entryPage) {
		return R.ok(crewLabor.workbench(arrangeId, sourcePage, entryPage));
	}

	/** 当前实际工厂中覆盖原派工人员的班组。 */
	@GetMapping("/dispatches/{arrangeId}/crews")
	@PreAuthorize(REVIEW)
	public R<List<CrewOption>> crews(@PathVariable String arrangeId) {
		return R.ok(crewLabor.crews(arrangeId));
	}

	/** 开工前核定班组，或在现场开始、完成、取消实际准备。 */
	@PostMapping("/dispatches/{arrangeId}/activity")
	@PreAuthorize(OPERATE)
	public R<Receipt> apply(@PathVariable String arrangeId, @RequestBody Command command) {
		try {
			return R.ok(crewLabor.apply(arrangeId, command));
		}
		catch (CheckedException exception) {
			return R.failed(exception.getMessage());
		}
	}

	/** 按原号取回本人办理的班组或准备动作回执。 */
	@GetMapping("/dispatches/{arrangeId}/activity/{requestId}")
	@PreAuthorize(OPERATE)
	public R<Receipt> activityReceipt(@PathVariable String arrangeId, @PathVariable String requestId) {
		return R.ok(crewLabor.receipt(arrangeId, requestId));
	}

	/** 按原号取回本人原申报、审批或作废动作回执。 */
	@GetMapping("/dispatches/{arrangeId}/entries/receipts/{requestId}")
	@PreAuthorize(OPERATE)
	public R<?> entryReceipt(@PathVariable Long arrangeId, @PathVariable String requestId) {
		return R.ok(labor.receipt(arrangeId, requestId));
	}

	/** 始终沿指定原派工和岗位权限读取个人申报、审核、作废原履历。 */
	@GetMapping("/dispatches/{arrangeId}/entries/{id}")
	@PreAuthorize(READ)
	public R<?> entryDetail(@PathVariable Long arrangeId, @PathVariable Long id) {
		return R.ok(labor.dispatchDetail(arrangeId, id));
	}

	/** 班组台账按本厂当时的原归属和实际作业窗口核到各张派工。 */
	@GetMapping("/crews/{teamId}/ledger")
	@PreAuthorize(REVIEW)
	public R<Page<CrewLedgerRow>> ledger(@PathVariable String teamId,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate through,
			@RequestParam(defaultValue = "1") long page) {
		return R.ok(crewLabor.ledger(teamId, from, through, page));
	}
}
