package com.kitex.mom.tpm.controller;

import cn.hutool.core.collection.CollUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.entity.SearchPage;
import com.kitex.common.core.util.R;
import com.kitex.common.excel.annotation.ResponseExcel;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.mom.tpm.entity.TpmCheckItemEntity;
import com.kitex.mom.tpm.service.TpmCheckItemService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 点/巡检项目
 *
 * @author kitex
 * @date 2025-02-18 17:40:04
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/tpmCheckItem")
@Tag(description = "tpmCheckItem", name = "点/巡检项目管理")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class TpmCheckItemController {

    private final TpmCheckItemService tpmCheckItemService;

    /**
     * 分页查询
     *
     * @param page         分页对象
     * @param tpmCheckItem 点/巡检项目
     * @return
     */
    @Operation(summary = "点/巡检项目分页查询", description = "点/巡检项目分页查询")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('tpm_tpmCheckItem_view')")
    public R<Page<TpmCheckItemEntity>> getCheckItemPage(@ParameterObject SearchPage page, @ParameterObject TpmCheckItemEntity tpmCheckItem) {
        return R.ok(tpmCheckItemService.pageItems(page.toMpPage(), tpmCheckItem));
    }


    /**
     * 通过id查询点/巡检项目
     *
     * @param id id
     * @return R
     */
    @Operation(summary = "通过id查询点/巡检项目", description = "通过id查询点/巡检项目")
    @GetMapping("/{id}")
    @PreAuthorize("@pms.hasPermission('tpm_tpmCheckItem_view')")
    public R<TpmCheckItemEntity> getById(@PathVariable("id") Long id) {
        return R.ok(tpmCheckItemService.readItem(id));
    }

    /**
     * 新增点/巡检项目
     *
     * @param tpmCheckItem 点/巡检项目
     * @return R
     */
    @Operation(summary = "新增点/巡检项目", description = "新增点/巡检项目")
    @SysLog("新增点/巡检项目")
    @PostMapping
    @PreAuthorize("@pms.hasPermission('tpm_tpmCheckItem_add')")
    public R<Boolean> save(@RequestBody TpmCheckItemEntity tpmCheckItem) {
        return R.ok(tpmCheckItemService.maintain(tpmCheckItem, true));
    }

    /**
     * 修改点/巡检项目
     *
     * @param tpmCheckItem 点/巡检项目
     * @return R
     */
    @Operation(summary = "修改点/巡检项目", description = "修改点/巡检项目")
    @SysLog("修改点/巡检项目")
    @PutMapping
    @PreAuthorize("@pms.hasPermission('tpm_tpmCheckItem_edit')")
    public R<Boolean> updateById(@RequestBody TpmCheckItemEntity tpmCheckItem) {
        return R.ok(tpmCheckItemService.maintain(tpmCheckItem, false));
    }

    /**
     * 通过id删除点/巡检项目
     *
     * @param ids id列表
     * @return R
     */
    @Operation(summary = "通过id删除点/巡检项目", description = "通过id删除点/巡检项目")
    @SysLog("通过id删除点/巡检项目")
    @DeleteMapping
    @PreAuthorize("@pms.hasPermission('tpm_tpmCheckItem_del')")
    public R<Boolean> removeItemById(@RequestBody Long[] ids) {
        return R.ok(tpmCheckItemService.removeItemById(CollUtil.toList(ids)));
    }


    /**
     * 导出excel 表格
     *
     * @param tpmCheckItem 查询条件
     * @param ids          导出指定ID
     * @return excel 文件流
     */
    @ResponseExcel
    @GetMapping("/export")
    @PreAuthorize("@pms.hasPermission('tpm_tpmCheckItem_export')")
    @Operation(summary = "导出点/巡检项目", description = "导出点/巡检项目数据到Excel")
    public List<TpmCheckItemEntity> export(TpmCheckItemEntity tpmCheckItem, Long[] ids) {
        return tpmCheckItemService.exportItems(tpmCheckItem, ids);
    }
}
