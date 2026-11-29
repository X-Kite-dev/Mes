package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesApsLocalScheduleDTO;
import com.kitex.mom.mes.dto.MesShortageBatchDTO;
import com.kitex.mom.mes.service.MesApsScheduleSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/mesApsSchedule")
@Tag(name = "APS局部重排MES执行闸门")
public class MesApsScheduleSyncController {
    private final MesApsScheduleSyncService service;

    @Inner
    @GetMapping("/internal/operation-states")
    @Operation(summary = "读取生产工序实际执行状态及权威指纹")
    public R<MesApsLocalScheduleDTO.StateBundle> operationStates(@RequestParam String planNo,
                                                                 @RequestParam String factoryCode) {
        return R.ok(service.operationStates(planNo, factoryCode));
    }

    @Inner
    @PostMapping("/internal/apply")
    @SysLog("APS局部重排同步MES")
    @Operation(summary = "幂等发布尚未执行工序的新APS计划")
    public R<MesApsLocalScheduleDTO.ApplyReceipt> apply(
            @RequestBody MesApsLocalScheduleDTO.ApplyCommand command) {
        return R.ok(service.apply(command));
    }

    /** 缺料选案、复核和回退共用同一物理工单范围。 */
    @Inner
    @GetMapping("/internal/shortage-states")
    @Operation(summary = "按来源计划识别缺料重排的物理工单")
    public R<MesApsLocalScheduleDTO.StateBundle> shortageStates(
            @RequestParam("planNo") String planNo, @RequestParam("factoryCode") String factoryCode) {
        return R.ok(service.shortageStates(planNo, factoryCode));
    }

    /** 原计划为合批的次来源时也沿同一批次主键查全部实际工序。 */
    @Inner
    @PostMapping("/internal/shortage-batch-states")
    @Operation(summary = "读取缺料重排所选批次的原工单")
    public R<MesApsLocalScheduleDTO.StateBundle> shortageBatchStates(
            @RequestParam("planNo") String planNo, @RequestParam("factoryCode") String factoryCode,
            @RequestBody MesShortageBatchDTO batch) {
        return R.ok(service.shortageBatchStates(planNo, factoryCode, batch));
    }

    /** 仅在原命令仍在车间生效时允许 PLAN 续记，现场已变化时返回原单核对原因。 */
    @Inner
    @PostMapping("/internal/shortage-decision")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_publish') or @pms.hasPermission('plan_shortageReplan_rollback')")
    @SysLog("核对缺料重排并同步原派工")
    @Operation(summary = "按缺料重排原请求同步或核对现行排程")
    public R<MesApsLocalScheduleDTO.ApplyReceipt> applyShortageDecision(
            @RequestBody MesApsLocalScheduleDTO.ApplyCommand command,
            @RequestParam("receiptOnly") boolean receiptOnly) {
        return R.ok(service.applyShortageDecision(command, receiptOnly));
    }
}
