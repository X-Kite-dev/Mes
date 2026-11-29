package com.kitex.mom.mes.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.dto.MesDispatchDeviceReadinessDTO;
import com.kitex.mom.mes.entity.MesDeviceGateRecordEntity;
import com.kitex.mom.mes.service.MesDeviceGateRecordService;
import com.kitex.mom.mes.service.impl.MesDispatchDeviceReadinessQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 设备核验履历与原派工设备条件的岗位查询入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesDeviceGateRecord")
@Tag(name = "MES设备运行门审计")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class MesDeviceGateRecordController {

    private final MesDeviceGateRecordService service;

    private final MesDispatchDeviceReadinessQuery readiness;

    /** 读取当前工厂所选派工的实时条件，实际开工时间取派工原单。 */
    @GetMapping("/dispatch/{arrangeId}/readiness")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show') or @pms.hasPermission('mesProduceTask:start')")
    @Operation(summary = "按派工核对设备开工条件")
    public R<MesDispatchDeviceReadinessDTO> dispatchReadiness(@PathVariable("arrangeId") Long arrangeId,
            @RequestParam("arrangeCode") String arrangeCode, @RequestParam("taskCode") String taskCode,
            @RequestParam("operationCode") String operationCode) {
        return R.ok(readiness.read(arrangeId, arrangeCode, taskCode, operationCode));
    }

    @Operation(summary = "设备运行门判定分页查询")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<IPage<MesDeviceGateRecordEntity>> page(Page<MesDeviceGateRecordEntity> page,
                                                    MesDeviceGateRecordEntity query) {
        QueryWrapper<MesDeviceGateRecordEntity> wrapper = QueryGenerator.initQueryWrapper(query);
        wrapper.lambda().orderByDesc(MesDeviceGateRecordEntity::getCheckTime)
                .orderByDesc(MesDeviceGateRecordEntity::getId);
        return R.ok(service.page(page, wrapper));
    }
}
