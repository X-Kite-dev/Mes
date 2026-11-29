package com.kitex.mom.mes.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.service.MesWrapRecordService;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import com.kitex.common.data.tenant.TenantContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 包装装箱记录
 *
 * @author kitex
 * @since 2025-04-01
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesWrapRecord")
@Tag(description = "mesWrapRecord", name = "包装装箱记录")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class MesWrapRecordController {

    private final MesWrapRecordService service;
    private final MesActualFactoryAccessService access;

    /**
     * 分页查询
     *
     * @param pageParam
     * @param query
     * @return
     */
    @Operation(summary = "分页查询", description = "分页查询")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('mesWrap:show')")
    public R<IPage<MesWrapRecordEntity>> page(Page<MesWrapRecordEntity> pageParam, MesWrapRecordEntity query) {
        QueryWrapper<MesWrapRecordEntity> autoQueryWrapper = QueryGenerator.initQueryWrapper(query);
        String factory = access.require("read");
        autoQueryWrapper.lambda().eq(MesWrapRecordEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWrapRecordEntity::getFactoryCode, factory)
                .orderByDesc(MesWrapRecordEntity::getCreateTime, MesWrapRecordEntity::getId);
        IPage<MesWrapRecordEntity> page = service.page(pageParam, autoQueryWrapper);
        service.loadBoxReportSources(page.getRecords(), factory);
        return R.ok(page);
    }

    /**
     * 数量
     *
     * @param query
     * @return
     */
    @Operation(summary = "数量", description = "数量")
    @GetMapping("/count")
    @PreAuthorize("@pms.hasPermission('mesWrap:show')")
    public R<Long> getCount(MesWrapRecordEntity query) {
        QueryWrapper<MesWrapRecordEntity> autoQueryWrapper = QueryGenerator.initQueryWrapper(query);
        autoQueryWrapper.lambda().eq(MesWrapRecordEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWrapRecordEntity::getFactoryCode, access.require("read"));
        return R.ok(service.count(autoQueryWrapper));
    }

    @Operation(summary = "可重组内容分页", description = "仅返回拆箱后仍有可用数量的内容记录")
    @GetMapping("/available/page")
    @PreAuthorize("@pms.hasPermission('mesWrap:show')")
    public R<IPage<MesWrapRecordEntity>> availablePage(Page<MesWrapRecordEntity> pageParam,
                                                       MesWrapRecordEntity query) {
        QueryWrapper<MesWrapRecordEntity> wrapper = QueryGenerator.initQueryWrapper(query);
        String factory = access.require("read");
        wrapper.eq("tenant_id", TenantContextHolder.getTenantId())
                .eq("factory_code", factory)
                .in("packing_status", "UNPACKED", "PARTIAL")
                .gt("available_quantity", 0)
                .orderByDesc("create_time");
        IPage<MesWrapRecordEntity> result = service.page(pageParam, wrapper);
        service.loadRepackModes(result.getRecords(), factory);
        return R.ok(result);
    }


    /**
     * 通过id删除
     *
     * @param id id列表
     * @return R
     */
    @Operation(summary = "通过id删除", description = "通过id删除")
    @SysLog("通过id删除")
    @DeleteMapping
    @PreAuthorize("@pms.hasPermission('mesWrap:delete')")
    public R<Void> removeById(Long id) {
        service.removeData(id);
        return R.ok();
    }
}
