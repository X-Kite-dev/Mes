package com.kitex.mom.mes.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.dto.MesOfflineReportReplayDTO;
import com.kitex.mom.mes.dto.MesReportCommandReceiptDTO;
import com.kitex.mom.mes.dto.MesReportRequestCloseVO;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.dto.MesTravelerPassBalanceDTO;
import com.kitex.mom.mes.dto.MesQuantityTimingDTO;
import com.kitex.mom.mes.dto.MesTravelerTimingDTO;
import com.kitex.mom.mes.entity.MesOfflineReportReplayEntity;
import com.kitex.mom.mes.entity.MesStationPassRecordEntity;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.mapper.MesStationPassRecordMapper;
import com.kitex.mom.mes.service.MesOfflineReportPermitService;
import com.kitex.mom.mes.service.MesOfflineReportReplayService;
import com.kitex.mom.mes.service.MesReportCommandService;
import com.kitex.mom.mes.service.MesTaskReportService;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import com.kitex.mom.mes.service.impl.MesStationPassQueryService;
import com.kitex.mom.mes.service.impl.MesTravelerPassHistoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "扫码过站与防错", description = "通用离散制造扫码过站、候选工序和防错履历")
@RestController
@RequestMapping("/mesTask/checkReport")
@RequiredArgsConstructor
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class MesStationPassController {
    private final MesStationPassQueryService queryService;
    private final MesTravelerPassHistoryService travelerHistory;
    private final MesTaskReportService reportService;
    private final MesReportCommandService reportCommands;
    private final MesOfflineReportPermitService offlineReportPermitService;
    private final MesOfflineReportReplayService offlineReportReplayService;
    private final MesStationPassRecordMapper passRecordMapper;
    private final MesActualFactoryAccessService factoryAccess;

    @Operation(summary = "APP扫码查询可执行工序", description = "兼容现有APP地址；候选由当前用户、流转卡归属和前序事实计算")
    @GetMapping("/detailListApp")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<Map<String, Object>> detailListApp(@RequestParam("transferCode") String transferCode) {
        return R.ok(queryService.preview(transferCode));
    }

    /** 固定工站在当前派工下预览流转卡可报量，最终数量在实际报工事务内复核。 */
    @Operation(summary = "按当前工站派工核流转卡可报量")
    @GetMapping("/traveler-quantity")
    @PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
    public R<Map<String, String>> travelerQuantity(@RequestParam("arrangeCode") String arrangeCode,
            @RequestParam("transferCode") String transferCode,
            @RequestParam(value = "includePostedReport", defaultValue = "false") boolean includePostedReport) {
        return R.ok(queryService.stationTravelerQuantity(arrangeCode, transferCode, includePostedReport));
    }

    /** 工站按本人已分配的单件派工核实规范码和执行轮次。 */
    @Operation(summary = "核对当前工站派工的单件扫码")
    @GetMapping("/station-serial-preview")
    @PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
    public R<Map<String, String>> stationSerialPreview(@RequestParam String arrangeCode,
            @RequestParam String transferCode, @RequestParam String reportMode) {
        return R.ok(queryService.stationSerialPreview(arrangeCode, transferCode, reportMode));
    }

    /** 工站按当前人员派工读取已下达的规则，来源报工发生前也可核对。 */
    @GetMapping("/traveler-timing/station/configuration")
    @PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
    public R<MesTravelerTimingDTO.Configuration> stationTimingConfiguration(@RequestParam String arrangeCode) {
        return R.ok(queryService.travelerConfiguration(arrangeCode, MesReportChannelEnum.STATION));
    }

    /** PDA 仅从开放移动报工的本人派工查原工艺时限。 */
    @GetMapping("/traveler-timing/mobile/configuration")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<MesTravelerTimingDTO.Configuration> mobileTimingConfiguration(@RequestParam String arrangeCode) {
        return R.ok(queryService.travelerConfiguration(arrangeCode, MesReportChannelEnum.MOBILE));
    }

    /** 工站从所选本人派工核数量报工时限，保留派工主键以核对同码来源。 */
    @Operation(summary = "工站核对数量报工时限")
    @GetMapping("/quantity-timing/station")
    @PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
    public R<MesQuantityTimingDTO> stationQuantityTiming(@RequestParam Long arrangeId, @RequestParam String arrangeCode) {
        return R.ok(queryService.quantityTiming(arrangeId, arrangeCode, MesReportChannelEnum.STATION));
    }

    /** 移动端从本人派工详情读取时间窗口，无需扫描卡码。 */
    @Operation(summary = "移动端核对数量报工时限")
    @GetMapping("/quantity-timing/mobile")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<MesQuantityTimingDTO> mobileQuantityTiming(@RequestParam Long arrangeId, @RequestParam String arrangeCode) {
        return R.ok(queryService.quantityTiming(arrangeId, arrangeCode, MesReportChannelEnum.MOBILE));
    }

    /** 工站人工报工岗位按本人派工和现场卡码在线核时。 */
    @Operation(summary = "工站核对流转卡报工窗口")
    @GetMapping("/traveler-timing/station")
    @PreAuthorize("@pms.hasPermission('mesTaskReport:report')")
    public R<MesTravelerTimingDTO> stationTiming(@RequestParam String arrangeCode, @RequestParam String transferCode) {
        return R.ok(queryService.travelerTiming(arrangeCode, transferCode, MesReportChannelEnum.STATION));
    }

    /** PDA 只能从移动报工权限入口核对本人的流转卡，不签发离线许可。 */
    @Operation(summary = "移动端核对流转卡报工窗口")
    @GetMapping("/traveler-timing/mobile")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<MesTravelerTimingDTO> mobileTiming(@RequestParam String arrangeCode, @RequestParam String transferCode) {
        return R.ok(queryService.travelerTiming(arrangeCode, transferCode, MesReportChannelEnum.MOBILE));
    }

    /** 按原工单、可选规范卡码分页查看普通轮次成功过站记录。 */
    @Operation(summary = "查询工单流转卡过站记录")
    @GetMapping("/traveler-passes")
    @PreAuthorize("@pms.hasPermission('mesStationPass:view')")
    public R<IPage<MesStationPassRecordEntity>> travelerPasses(@RequestParam String taskCode,
            @RequestParam(required = false) String transferCode, @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        return R.ok(travelerHistory.page(taskCode, transferCode, current, size));
    }

    /** 原过站快照与当前节点数量分别取证，仅供现场对账。 */
    @Operation(summary = "核对流转卡过站原量与当前差额")
    @GetMapping("/traveler-passes/{passId}")
    @PreAuthorize("@pms.hasPermission('mesStationPass:view')")
    public R<MesTravelerPassBalanceDTO> travelerPassBalance(@RequestParam String taskCode, @PathVariable Long passId) {
        return R.ok(travelerHistory.balance(taskCode, passId));
    }

    @Operation(summary = "APP执行过站报工", description = "兼容现有APP地址；实际进入统一报工、防错、库存和质量事务")
    @PostMapping("/reportManage")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<Void> reportManage(@RequestBody MesTaskReportVO command) {
        reportService.reportMobile(command);
        return R.ok();
    }

    @PostMapping("/close-unaccepted")
    @Operation(summary = "移动端封存未受理原号", description = "不能删除未知原号或把成功报工当作未执行")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<MesReportCommandReceiptDTO> closeUnaccepted(@RequestBody MesReportRequestCloseVO input) {
        return R.ok(reportCommands.closeUnaccepted(input.getCommand(), MesReportChannelEnum.MOBILE, input.getReason()));
    }

    @Operation(summary = "批量重放PDA弱网报工",
            description = "逐条校验短时授权并进入在线报工同一事务；单条业务拒绝不会阻断同批其他命令")
    @PostMapping("/offline/replay")
    @PreAuthorize("@pms.hasPermission('mesStationPass:report')")
    public R<MesOfflineReportReplayDTO.BatchResult> replayOffline(
            @RequestBody MesOfflineReportReplayDTO.BatchRequest request) {
        return R.ok(offlineReportPermitService.replay(request));
    }

    @Operation(summary = "弱网报工重放审计分页查询",
            description = "管理端核对PDA弱网命令的采集、接收、尝试、拒绝原因和最终报工事实")
    @GetMapping("/offline/replay/page")
    @PreAuthorize("@pms.hasPermission('mesStationPass:view')")
    public R<IPage<MesOfflineReportReplayEntity>> replayPage(Page<MesOfflineReportReplayEntity> page,
                                                             MesOfflineReportReplayEntity query) {
        QueryWrapper<MesOfflineReportReplayEntity> wrapper = QueryGenerator.initQueryWrapper(query);
        wrapper.lambda().eq(MesOfflineReportReplayEntity::getFactoryCode, factoryAccess.require("read"))
                .orderByDesc(MesOfflineReportReplayEntity::getReceivedAt)
                .orderByDesc(MesOfflineReportReplayEntity::getId);
        return R.ok(offlineReportReplayService.page(page, wrapper));
    }

    @Operation(summary = "查询标识过站防错履历")
    @GetMapping("/history")
    @PreAuthorize("@pms.hasPermission('mesStationPass:view','mesStationPass:report')")
    public R<List<MesStationPassRecordEntity>> history(@RequestParam("transferCode") String transferCode) {
        String factory = factoryAccess.require("read");
        List<String> resolvedCodes = queryService.historyTransferCodes(transferCode);
        return R.ok(passRecordMapper.selectList(new LambdaQueryWrapper<MesStationPassRecordEntity>()
                .eq(MesStationPassRecordEntity::getFactoryCode, factory)
                .in(MesStationPassRecordEntity::getTransferCode, resolvedCodes)
                .orderByAsc(MesStationPassRecordEntity::getCheckedTime)
                .orderByAsc(MesStationPassRecordEntity::getId)));
    }

    @Operation(summary = "过站防错履历分页查询", description = "查询所有报工模式的放行与阻断判定，阻断事实不会随报工事务回滚")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('mesStationPass:view')")
    public R<IPage<MesStationPassRecordEntity>> page(Page<MesStationPassRecordEntity> page,
                                                     MesStationPassRecordEntity query) {
        QueryWrapper<MesStationPassRecordEntity> wrapper = QueryGenerator.initQueryWrapper(query);
        wrapper.lambda().eq(MesStationPassRecordEntity::getFactoryCode, factoryAccess.require("read"))
                .orderByDesc(MesStationPassRecordEntity::getCheckedTime)
                .orderByDesc(MesStationPassRecordEntity::getId);
        return R.ok(passRecordMapper.selectPage(page, wrapper));
    }
}
