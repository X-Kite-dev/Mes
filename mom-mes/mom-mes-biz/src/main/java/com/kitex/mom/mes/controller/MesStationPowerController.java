package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesStationPowerStatus;
import com.kitex.mom.mes.service.impl.MesStationPowerJournal;
import com.kitex.mom.mes.service.impl.MesStationPowerReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 工站作业员按原号查回或补登本人已完成的开机操作。 */
@RestController
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
@RequestMapping("/mesTask/arrange")
public class MesStationPowerController {

    private final MesStationPowerJournal stationPowerJournal;
    private final MesStationPowerReconciliationService reconciliation;

    /** 当前工厂、原作业员在指定工位最近办理的开机请求。 */
    @GetMapping("/deviceStart/requests")
    @Operation(summary = "查看本人工站开机记录")
    public R<List<MesStationPowerStatus>> recentStationPower(@RequestParam String worksiteCode) {
        return R.ok(stationPowerJournal.recent(worksiteCode));
    }

    /** 已登录人员按原请求查询自己在当前工厂的开机回执，无需重新打开活动派工。 */
    @GetMapping("/deviceStart/receipt")
    @Operation(summary = "按原工站请求核对开机结果")
    public R<MesStationPowerStatus> stationPowerReceipt(@RequestParam String requestId) {
        return R.ok(stationPowerJournal.observe(requestId));
    }

    /** 只传原请求和当前工位。点检内容由服务端按原件取回。 */
    public record Recovery(
            @Schema(description = "本人的原开机请求号") String requestId,
            @Schema(description = "当前选择的原工位编码") String worksiteCode) {
    }

    @PostMapping("/deviceStart/reconcile")
    @Operation(summary = "凭原点检补登开机履历")
    public R<MesStationPowerStatus> reconcile(@RequestBody Recovery command) {
        return R.ok(reconciliation.record(command.requestId(), command.worksiteCode()));
    }
}
