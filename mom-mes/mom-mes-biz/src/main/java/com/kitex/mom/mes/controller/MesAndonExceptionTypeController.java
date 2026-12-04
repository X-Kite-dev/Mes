package com.kitex.mom.mes.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.dto.AndonExceptionTypeCommand;
import com.kitex.mom.mes.dto.AndonFaultOptions;
import com.kitex.mom.mes.entity.MesAndonExceptionTypeEntity;
import com.kitex.mom.mes.service.MesAndonExceptionTypeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 安灯异常类型维护及登记端选项。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesAndonExceptionType")
@Tag(description = "mesAndonExceptionType", name = "安灯异常类型配置管理")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class MesAndonExceptionTypeController {

    private final MesAndonExceptionTypeService service;

    /**
     * 管理员查询当前实际工厂的异常类型。
     *
     * @param pageParam 分页参数
     * @param query 异常编码、名称及展示方式等查询条件
     * @return 工厂内满足条件的配置记录
     */
    @Operation(summary = "异常类型分页")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('andonExceptionType:show')")
    public R<IPage<MesAndonExceptionTypeEntity>> page(Page<MesAndonExceptionTypeEntity> pageParam,
                                                     MesAndonExceptionTypeEntity query) {
        return R.ok(service.page(pageParam, scopedQuery(query)));
    }

    /**
     * 为安灯发起、查看及处理流程配置提供当前工厂的异常类型选项。
     *
     * @param query 工站使用 benchShow=1 只查询展示类型
     * @return 当前工厂匹配的异常类型
     */
    @Operation(summary = "查询安灯异常类型选项")
    @GetMapping("/list")
    @PreAuthorize("@pms.hasPermission('andonRecord:add','andonRecord:show','andonExceptionType:show',"
            + "'andonHandleConfig:show','andonHandleConfig:add','andonHandleConfig:edit')")
    public R<List<MesAndonExceptionTypeEntity>> list(MesAndonExceptionTypeEntity query) {
        return R.ok(service.list(scopedQuery(query)));
    }

    /**
     * 登记时按精确异常类型编码查询故障分类选项。
     *
     * @param typeCode 当前工厂的异常类型编码
     * @return 实际采集方式及同组织的 TPM 故障分类
     */
    @Operation(summary = "查询异常类型的故障分类")
    @GetMapping("/fault-options")
    @PreAuthorize("@pms.hasPermission('andonRecord:add')")
    public R<AndonFaultOptions> faultOptions(@RequestParam("typeCode") String typeCode) {
        return R.ok(service.faultOptions(typeCode));
    }

    /** 读取同一工厂的异常类型配置。 */
    @Operation(summary = "查看异常类型")
    @GetMapping("/{id}")
    @PreAuthorize("@pms.hasPermission('andonExceptionType:show')")
    public R<MesAndonExceptionTypeEntity> getById(@PathVariable("id") Long id) {
        return R.ok(service.readType(id));
    }

    /** 在当前授权工厂新增异常类型，编码与其他类型冲突时拒绝。 */
    @Operation(summary = "新增异常类型")
    @SysLog("新增安灯异常类型配置")
    @PostMapping
    @PreAuthorize("@pms.hasPermission('andonExceptionType:add')")
    public R<Void> save(@RequestBody AndonExceptionTypeCommand command) {
        service.createType(command);
        return R.ok();
    }

    /** 更新当前工厂的原配置。采集规则作用于后续安灯。 */
    @Operation(summary = "修改异常类型")
    @SysLog("修改安灯异常类型配置")
    @PutMapping
    @PreAuthorize("@pms.hasPermission('andonExceptionType:edit')")
    public R<Void> updateById(@RequestBody AndonExceptionTypeCommand command) {
        service.updateType(command);
        return R.ok();
    }

    /** 删除未被处理流程引用的类型。原安灯仍可按保存时的名称及分类查看。 */
    @Operation(summary = "删除异常类型")
    @SysLog("删除安灯异常类型配置")
    @DeleteMapping
    @PreAuthorize("@pms.hasPermission('andonExceptionType:delete')")
    public R<Void> removeById(@RequestBody List<Long> ids) {
        service.removeTypes(ids);
        return R.ok();
    }

    private QueryWrapper<MesAndonExceptionTypeEntity> scopedQuery(MesAndonExceptionTypeEntity query) {
        String factory = service.authorizeFactory("read");
        QueryWrapper<MesAndonExceptionTypeEntity> filters = QueryGenerator.initQueryWrapper(query);
        filters.lambda().eq(MesAndonExceptionTypeEntity::getFactoryCode, factory)
                .orderByDesc(MesAndonExceptionTypeEntity::getCreateTime);
        return filters;
    }
}
