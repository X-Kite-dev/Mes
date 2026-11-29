package com.kitex.mom.mes.controller;


import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.entity.MesTaskDeviceRecordEntity;
import com.kitex.mom.mes.service.MesTaskDeviceRecordService;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 生产报工-设备开机记录
 *
 * @author kitex
 * @since 2025-04-21
 */
@Tag(description = "mesTaskDeviceRecord", name = "生产报工-操作明细")
@RestController
@RequestMapping("/mesTask/device/record")
@RequiredArgsConstructor
public class MesTaskDeviceRecordController {

    private final MesTaskDeviceRecordService service;


    private final MesActualFactoryAccessService factoryAccess;

    /** 按当前可读工厂查询开机与换模记录，可凭 PAD 返回的长整型原记录主键定位。 */
    @Operation(summary = "分页查询工站设备操作记录")
    @GetMapping("/page")
    public R<IPage<MesTaskDeviceRecordEntity>> page(Page<MesTaskDeviceRecordEntity> pageParam, MesTaskDeviceRecordEntity query,
                                                    @RequestParam(required = false) Long recordId) {
        QueryWrapper<MesTaskDeviceRecordEntity> autoQueryWrapper = QueryGenerator.initQueryWrapper(query);
        autoQueryWrapper.lambda()
                .eq(MesTaskDeviceRecordEntity::getFactoryCode, factoryAccess.require("read"))
                .eq(MesTaskDeviceRecordEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(recordId != null, MesTaskDeviceRecordEntity::getId, recordId)
                .orderByDesc(MesTaskDeviceRecordEntity::getCreateTime, MesTaskDeviceRecordEntity::getId);
        return R.ok(service.page(pageParam, autoQueryWrapper));
    }


}
