package com.kitex.mom.mes.controller;


import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.dto.*;
import com.kitex.mom.mes.entity.MesChangeoverExecutionEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import com.kitex.mom.mes.service.MesTaskArrangeService;
import com.kitex.mom.tpm.dto.DeviceCheckTaskStartDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 生产派工
 *
 * @author kitex
 * @since 2025-05-06
 */
@Tag(description = "mesTaskArrange", name = "生产派工")
@RestController
@RequestMapping("/mesTask/arrange")
@RequiredArgsConstructor
public class MesTaskArrangeController {

    private final MesTaskArrangeService service;

    @Operation(summary = "工单派工工作台", description = "按当前租户和工厂查询工单、工序及派工状态")
    @GetMapping("/workbench/page")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<IPage<MesDispatchWorkbenchDTO>> workbenchPage(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String taskCode,
            @RequestParam(required = false) String matCode,
            @RequestParam(required = false) String workshopCode,
            @RequestParam(required = false) String status) {
        return R.ok(service.workbenchPage(current, size, taskCode, matCode, workshopCode, status));
    }


    @Operation(summary = "生产派工分页", description = "生产派工分页")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<IPage<MesTaskArrangeEntity>> page(Page<MesTaskArrangeEntity> pageParam, MesTaskArrangeEntity query) {
        QueryWrapper<MesTaskArrangeEntity> autoQueryWrapper = QueryGenerator.initQueryWrapper(query);
        autoQueryWrapper.lambda().orderByDesc(MesTaskArrangeEntity::getCreateTime);
        return R.ok(service.page(pageParam, autoQueryWrapper));
    }

    /**
     * pad 派工分页
     *
     * @param pageParam
     * @param query
     * @return
     */
    @Operation(summary = "生产派工分页", description = "生产派工分页")
    @GetMapping("/pad/page")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<IPage<MesTaskArrangeEntity>> padPage(Page<MesTaskArrangeEntity> pageParam, MesTaskArrangeEntity query) {
        return R.ok(service.padPage(pageParam, query));
    }

    @Operation(summary = "查询详情", description = "查询详情")
    @GetMapping("/findById")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<MesTaskArrangeEntity> findById(Long id) {
        return R.ok(service.observeScopedDetail(id));
    }

    @Operation(summary = "派工列表", description = "派工列表")
    @GetMapping("/list")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<List<MesTaskArrangeEntity>> list(MesTaskArrangeEntity query) {
        QueryWrapper<MesTaskArrangeEntity> autoQueryWrapper = QueryGenerator.initQueryWrapper(query);
        autoQueryWrapper.lambda().orderByDesc(MesTaskArrangeEntity::getCreateTime);
        return R.ok(service.list(autoQueryWrapper));
    }

    @Operation(summary = "派工明细", description = "派工明细")
    @GetMapping("/arrangeDetail")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<List<MesTaskArrangeEntity>> arrangeDetail(String produceTaskCode) {
        return R.ok(service.list(new LambdaQueryWrapper<MesTaskArrangeEntity>().eq(MesTaskArrangeEntity::getProduceTaskCode, produceTaskCode)));
    }

    @Operation(summary = "派工", description = "派工")
    @PostMapping("/arrange")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:arrange')")
    public R<Void> arrange(@RequestBody MesTaskArrangeDTO dto) {
        service.arrange(dto);
        return R.ok();
    }

    @Operation(summary = "多班次派工", description = "同一工单的多个班次原子提交")
    @PostMapping("/arrange-batch")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:arrange')")
    public R<Void> arrangeBatch(@RequestBody List<MesTaskArrangeDTO> batches) {
        service.arrangeBatch(batches);
        return R.ok();
    }

    @Operation(summary = "排产发布列表", description = "排产发布列表")
    @GetMapping("/statusList")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<List<MesTaskArrangeStatusDTO>> queryStatusList(String worksiteCode, String shiftCode, String workshopCode) {
        return R.ok(service.queryStatusList(worksiteCode, shiftCode, workshopCode));
    }

    @Operation(summary = "查询详情", description = "查询详情")
    @GetMapping("/getCurrentTask")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<MesArrangeTaskVO> getCurrentTask(String shiftCode, String workshopCode, String worksiteCode,
            Long arrangeId) {
        return R.ok(service.getCurrentTask(shiftCode, workshopCode, worksiteCode, arrangeId));
    }

    /** 当前实名、班次、车间及实际工站的在制候选，分页只返回选择所需摘要。 */
    @Operation(summary = "当前工站在制派工候选")
    @GetMapping("/running-candidates")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<IPage<MesRunningDispatchVO>> runningCandidates(Page<MesTaskArrangeEntity> page,
            String shiftCode, String workshopCode, String worksiteCode, String keyword) {
        return R.ok(service.runningCandidates(page, shiftCode, workshopCode, worksiteCode, keyword));
    }

    @Operation(summary = "查询实际工站的活动派工和设备")
    @GetMapping("/getCurrentDevice")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<MesArrangeDeviceVO> getCurrentDevice(String shiftCode, String workshopCode, String worksiteCode,
                                                  @RequestParam(required = false) Long arrangeId) {
        return R.ok(service.getRunningDevice(shiftCode, workshopCode, worksiteCode, arrangeId));
    }

    @Operation(summary = "查询详情", description = "查询详情")
    @GetMapping("/getBomList")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<List<MdmBomChildListDTO>> getBomList(String code) {
        return R.ok(service.getBomList(code));
    }

    @Operation(summary = "按原工单查询冻结 BOM 需求、投料与消耗当量")
    @GetMapping("/getBomListByTaskCode")
    @PreAuthorize("@pms.hasPermission('mesTask:show')")
    public R<List<MdmBomChildListDTO>> getBomListByTaskCode(String code) {
        return R.ok(service.getBomListByTaskCode(code));
    }

    @Operation(summary = "任务接收", description = "任务接收")
    @PostMapping("/receive")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:receive')")
    public R<Void> receive(Long id, String worksiteCode) {
        service.receive(id, worksiteCode);
        return R.ok();
    }

    @Operation(summary = "按APS锁定结果扫码领用工装")
    @PostMapping("/tooling/check-in")
    public R<Void> checkInToolings(@RequestBody MesToolingCheckInDTO dto) {
        service.checkInToolings(dto);
        return R.ok();
    }

    /** 作业员从原派工补核历史固定消耗，完工权限与实名归属须同时满足。 */
    @Operation(summary = "核对派工固定用量")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:finish')")
    @PostMapping("/tooling/{arrangeId}/reconcile-fixed")
    public R<Void> reconcileFixedTooling(@PathVariable("arrangeId") Long arrangeId) {
        service.reconcileFixedTooling(arrangeId);
        return R.ok();
    }

    @Operation(summary = "查询派工任务工装执行记录")
    @GetMapping("/tooling/executions")
    public R<List<MesToolingExecutionEntity>> listToolingExecutions(Long arrangeId) {
        return R.ok(service.listToolingExecutions(arrangeId));
    }

    /** 现场工具领用面板按实际派工轮次区分可办理明细与历史。 */
    @Operation(summary = "查询派工工装轮次和领还明细")
    @GetMapping("/tooling/executions/scope")
    public R<MesToolingCheckInDTO.ExecutionScope> toolingExecutionScope(@RequestParam Long arrangeId) {
        return R.ok(service.toolingExecutionScope(arrangeId));
    }

    @Operation(summary = "任务开工", description = "任务开工")
    @PostMapping("/start")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:start')")
    public R<Void> start(Long id, @RequestParam(required = false) String worksiteCode) {
        if (worksiteCode == null) {
            service.start(id);
        } else {
            service.startAtWorksite(id, worksiteCode);
        }
        return R.ok();
    }

    @Operation(summary = "查询派工连续生产时间段")
    @GetMapping("/execution/segments")
    public R<List<MesTaskExecutionSegmentEntity>> executionSegments(Long arrangeId) {
        return R.ok(service.listExecutionSegments(arrangeId));
    }

    @Operation(summary = "暂停", description = "暂停")
    @PostMapping("/pause")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:pause')")
    public R<Void> pause(Long id) {
        service.pause(id);
        return R.ok();
    }

    @Operation(summary = "关闭", description = "暂停")
    @PostMapping("/close")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:close')")
    public R<Void> close(Long id) {
        service.close(id);
        return R.ok();
    }

    @Operation(summary = "完工", description = "完工")
    @PostMapping("/finish")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:finish')")
    public R<Void> finish(Long id) {
        service.finish(id);
        return R.ok();
    }

    /** 新版工站写入口。旧服务缺少该路径时，终端可直接查原号。 */
    @PostMapping("/deviceStart/station")
    @Operation(summary = "按原工站请求办理设备开机")
    @PreAuthorize("isAuthenticated()")
    public R<MesDevicePowerReceipt> startStation(@RequestBody DeviceCheckTaskStartDto dto) {
        if (dto.getPowerRequestId() == null || Boolean.TRUE.equals(dto.getChangeMold())) {
            return R.failed("请选择原派工并提交开机请求号");
        }
        return R.ok(service.deviceStart(dto));
    }

    @Operation(summary = "设备开机/换模", description = "设备开机/换模")
    @PostMapping("/deviceStart")
    @PreAuthorize("#deviceCheckTaskStartDto != null and (#deviceCheckTaskStartDto.changeMold != true or (@pms.hasPermission('mesChangeoverExecution:view') and @pms.hasPermission('mesChangeoverExecution:complete')))")
    public R<MesDevicePowerReceipt> deviceStart(@RequestBody DeviceCheckTaskStartDto deviceCheckTaskStartDto) {
        if (deviceCheckTaskStartDto.getPowerRequestId() != null) {
            return R.failed("请从原工站开机入口办理");
        }
        return R.ok(service.deviceStart(deviceCheckTaskStartDto));
    }

    @Operation(summary = "开始换型并建立计时账")
    @PostMapping("/changeover/begin")
    @PreAuthorize("@pms.hasPermission('mesChangeoverExecution:view') and @pms.hasPermission('mesChangeoverExecution:start')")
    public R<MesChangeoverExecutionEntity> beginChangeover(@RequestBody MesChangeoverStartDTO dto) {
        return R.ok(service.beginChangeover(dto));
    }

    @Operation(summary = "取消未完成换型")
    @PostMapping("/changeover/cancel")
    @PreAuthorize("@pms.hasPermission('mesChangeoverExecution:view') and @pms.hasPermission('mesChangeoverExecution:cancel')")
    public R<Void> cancelChangeover(@RequestBody MesChangeoverCancelDTO dto) {
        service.cancelChangeover(dto);
        return R.ok();
    }

    @Operation(summary = "派工班组查询", description = "派工班组查询")
    @GetMapping("/arrangeShift")
    public R<List<String>> arrangeShift(String produceTaskCode) {
        return R.ok(service.list(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                        .eq(MesTaskArrangeEntity::getProduceTaskCode, produceTaskCode))
                .stream().map(MesTaskArrangeEntity::getShiftCode).toList());
    }
}
