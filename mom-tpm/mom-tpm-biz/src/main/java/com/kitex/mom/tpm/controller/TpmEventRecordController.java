package com.kitex.mom.tpm.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.tpm.entity.TpmEventRecordEntity;
import com.kitex.mom.tpm.service.TpmEventRecordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * TPM设备事件记录表
 *
 * @author kitex
 * @date 2025-03-18 10:07:01
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/tpmEventRecord")
@Tag(description = "tpmEventRecord", name = "TPM设备事件记录表管理")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class TpmEventRecordController {

    private final TpmEventRecordService tpmEventRecordService;

    /**
     * 新增TPM设备事件记录表
     */
    @Operation(summary = "新增TPM设备事件记录表", description = "新增TPM设备事件记录表")
    @PostMapping
    public R saveBatch(@RequestBody List<TpmEventRecordEntity> tpmEventRecord) {
        // TPI 开机履历只由已确认开机的本地事务登记，通用事件入口不接受调用方自报的点检原件。
        if (tpmEventRecord == null || tpmEventRecord.stream().anyMatch(row -> row == null
                || ("power_on".equals(row.getEventSource()) && row.getEventCode() != null
                    && row.getEventCode().startsWith("TPI-")))) {
            throw new CheckedException("开机点检履历须从原任务办理");
        }
        return R.ok(tpmEventRecordService.saveBatch(tpmEventRecord));
    }

    /**
     * 根据设备编码查询事件记录
     */
    @Operation(summary = "根据设备编码查询事件记录", description = "根据设备编码查询事件记录")
    @GetMapping("/getByDeviceCode")
    public R getByDeviceCode(@RequestParam("deviceCode") String deviceCode) {
        return R.ok(tpmEventRecordService.forDevice(deviceCode));
    }

    @Operation(summary = "设备开机记录分页查询", description = "设备开机记录分页查询")
    @GetMapping("/page")
    public R<IPage<TpmEventRecordEntity>> page(Page<TpmEventRecordEntity> pageParam, TpmEventRecordEntity query) {
        return R.ok(tpmEventRecordService.history(pageParam, query));
    }

}
