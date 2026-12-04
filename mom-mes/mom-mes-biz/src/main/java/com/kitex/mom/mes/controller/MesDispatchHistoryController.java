package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesDispatchHistoryDTO.Detail;
import com.kitex.mom.mes.dto.MesDispatchHistoryDTO.NoteCommand;
import com.kitex.mom.mes.dto.MesDispatchHistoryDTO.PrintCommand;
import com.kitex.mom.mes.dto.MesDispatchHistoryDTO.Query;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO;
import com.kitex.mom.mes.service.impl.MesDispatchHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/mesDispatchHistory")
@PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
public class MesDispatchHistoryController {
    private final MesDispatchHistoryService service;

    @GetMapping("/page")
    public R<Map<String, Object>> page(Query query) {
        return R.ok(service.page(query));
    }

    @GetMapping("/{arrangeId}")
    public R<Detail> detail(@PathVariable String arrangeId) {
        return R.ok(service.detail(arrangeId));
    }

	/** 具有派工和报工查看权限的人员按原派工查看当前产出及纠正结果。 */
	@GetMapping("/{arrangeId}/report-output")
	@PreAuthorize("@pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesTaskReport:show')")
	public R<MesDispatchReportOutputDTO.View> reportOutput(@PathVariable String arrangeId,
			@RequestParam(defaultValue = "1") int current, @RequestParam(defaultValue = "20") int size) {
		return R.ok(service.reportOutput(arrangeId, current, size));
	}

	/** 具备报检查看权限后才能从报工追查关联任务；其它派工的报工号不能用于此入口。 */
	@GetMapping("/{arrangeId}/report-output/{reportId}/inspections")
	@PreAuthorize("@pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mesInspectionGenRecord:show')")
	public R<MesDispatchReportOutputDTO.InspectionSource> reportInspections(@PathVariable String arrangeId,
			@PathVariable String reportId) {
		return R.ok(service.reportInspections(arrangeId, reportId));
	}

	/** 从原报工查看同次报检涉及的各笔报工及其当前质量余额，含同工序的其他班次派工。 */
	@GetMapping("/{arrangeId}/report-output/{reportId}/inspections/{recordId}/reports")
	@PreAuthorize("@pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mesInspectionGenRecord:show')")
	public R<MesDispatchReportOutputDTO.InspectionReports> inspectionReports(@PathVariable String arrangeId,
			@PathVariable String reportId, @PathVariable String recordId, @RequestParam(defaultValue = "0") String after) {
		return R.ok(service.inspectionReports(arrangeId, reportId, recordId, after));
	}

	/** QMS 以收样人员的访问令牌取得原报工及检验来源，工厂按实际读权限核实。 */
	@GetMapping("/{arrangeId}/report-output/{reportId}/handover-source")
	@PreAuthorize("@pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesTaskReport:show')"
			+ " and @pms.hasPermission('mesInspectionGenRecord:show')")
	public R<MesDispatchReportOutputDTO.HandoverSource> handoverSource(@PathVariable String arrangeId,
			@PathVariable String reportId) {
		return R.ok(service.handoverSource(arrangeId, reportId));
	}

	/** QMS提交岗按原任务取一笔已关联的数量报工，不授予 MES 派工查询权限。 */
	@GetMapping("/{arrangeId}/report-output/{reportId}/quantity-inspection-original")
	@PreAuthorize("@pms.hasPermission('procedureTask:submit')")
	public R<MesDispatchReportOutputDTO.HandoverSource> quantityInspectionOriginal(@PathVariable String arrangeId,
			@PathVariable String reportId, @RequestParam String inspectionId, @RequestParam String sourceRequestId) {
		return R.ok(service.quantityInspectionOriginal(arrangeId, reportId, inspectionId, sourceRequestId));
	}

    @GetMapping("/{arrangeId}/notes")
    public R<Map<String, Object>> notes(@PathVariable String arrangeId,
                                        @RequestParam(defaultValue = "1") int current, @RequestParam(defaultValue = "20") int size) {
        return R.ok(service.notes(arrangeId, current, size));
    }

    @PostMapping("/notes")
    public R<Map<String, Object>> note(@RequestBody NoteCommand command) {
        return R.ok(service.note(command));
    }

    @GetMapping("/note-requests/{requestId}")
    public R<Map<String, Object>> noteReceipt(@PathVariable String requestId) {
        return R.ok(service.noteReceipt(requestId));
    }

    @PostMapping("/notes/cancel-original")
    public R<Map<String, Object>> cancelNote(@RequestBody NoteCommand command) {
        return R.ok(service.cancelNote(command));
    }

    @GetMapping("/print-template/{templateId}")
    public R<Map<String, Object>> printTemplate(@PathVariable String templateId) {
        return R.ok(service.printTemplate(templateId));
    }

    @PostMapping("/print-preview")
    public R<Map<String, Object>> printPreview(@RequestBody PrintCommand command) {
        return R.ok(service.printPreview(command));
    }
}
