package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesOrderVO;
import com.kitex.mom.mes.dto.MesTaskProcessVO;
import com.kitex.mom.mes.dto.ProcessDefectRateDTO;
import com.kitex.mom.mes.dto.StatisticsRangeQueryDTO;
import com.kitex.mom.mes.dto.WorkOrderStatisticsDTO;
import com.kitex.mom.mes.service.MesStatisticsRange;
import com.kitex.mom.mes.service.MesStatisticsService;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 生产看板
 *
 * @author kitex
 * @since 2024-04-07
 */
@Tag(description = "statistics", name = "生产看板")
@RestController
@RequestMapping("/statistics")
@RequiredArgsConstructor
public class MesStatisticsController {

    private final MesStatisticsService service;
    private final MesActualFactoryAccessService access;

    @Operation(summary = "获取出货产品数（支持时间范围）", description = "获取出货产品数（支持时间范围）")
    @GetMapping("/productNum")
    public R<Map<String, Object>> getProductNum(@ParameterObject StatisticsRangeQueryDTO query) {
        Map<String, Object> result = service.getProductNum(authorizedRange(query));
        return R.ok(result);
    }

    @Operation(summary = "获取生产工单数（支持时间范围）", description = "获取生产工单数（支持时间范围）")
    @GetMapping("/taskNum")
    public R<Map<String, Object>> getTaskNum(@ParameterObject StatisticsRangeQueryDTO query) {
        Map<String, Object> result = service.getTaskNum(authorizedRange(query));
        return R.ok(result);
    }

    @Operation(summary = "获取在制品数（支持时间范围）", description = "获取在制品数（支持时间范围）")
    @GetMapping("/wipNum")
    public R<Map<String, Object>> getWipNum(@ParameterObject StatisticsRangeQueryDTO query) {
        Map<String, Object> result = service.getWipNum(authorizedRange(query));
        return R.ok(result);
    }

    @Operation(summary = "获取不良品数（支持时间范围）", description = "获取不良品数（支持时间范围）")
    @GetMapping("/badNum")
    public R<Map<String, Object>> getBadNum(@ParameterObject StatisticsRangeQueryDTO query) {
        Map<String, Object> result = service.getBadNum(authorizedRange(query));
        return R.ok(result);
    }

    @Operation(summary = "获取工单数量统计数据（支持时间范围）", description = "获取工单数量统计数据（支持时间范围）")
    @GetMapping("/taskChartsWithTimeRange")
    public R<List<WorkOrderStatisticsDTO>> taskChartsWithTimeRange(
            @ParameterObject StatisticsRangeQueryDTO query) {
        List<WorkOrderStatisticsDTO> statistics = service.getWorkOrderStatistics(authorizedRange(query));
        return R.ok(statistics);
    }

    @Operation(summary = "工序不良率排名（支持时间范围）", description = "工序不良率排名（支持时间范围）")
    @GetMapping("/badRankWithTimeRange")
    public R<List<ProcessDefectRateDTO>> badRankWithTimeRange(
            @ParameterObject StatisticsRangeQueryDTO query,
            @Parameter(description = "返回数量限制") @RequestParam(defaultValue = "10") Integer limit) {
        List<ProcessDefectRateDTO> statistics = service.getProcessDefectRateRanking(authorizedRange(query), limit);
        return R.ok(statistics);
    }

    @Operation(summary = "获取工单实时进度列表（支持时间范围）", description = "获取工单实时进度列表（支持时间范围）")
    @GetMapping("/taskProgressList")
    public R<List<MesTaskProcessVO>> getTaskProgressList(
            @ParameterObject StatisticsRangeQueryDTO query,
            @Parameter(description = "返回数量限制") @RequestParam(defaultValue = "10") Integer limit) {
        List<MesTaskProcessVO> result = service.getTaskProgressList(authorizedRange(query), limit);
        return R.ok(result);
    }

    @Operation(summary = "出货订单数据", description = "出货订单数据")
    @GetMapping("/orderList")
    public R<List<MesOrderVO>> orderList(String startTime, String endTime) {
        access.require("read");
        return R.ok(service.getOrderList(startTime, endTime));
    }

    /** 生产数据查询必须归属当前账户可读取的实际工厂。 */
    private MesStatisticsRange authorizedRange(StatisticsRangeQueryDTO query) {
        access.require("read");
        return MesStatisticsRange.from(query);
    }
}
