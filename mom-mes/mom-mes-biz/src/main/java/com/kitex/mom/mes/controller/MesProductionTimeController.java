package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesEquipmentRuntimeDTO;
import com.kitex.mom.mes.dto.MesProductionPersonTimeDTO;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Result;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.StandardComparison;
import com.kitex.mom.mes.service.impl.MesProductionPersonTimeService;
import com.kitex.mom.mes.service.impl.MesEquipmentRuntimeService;
import com.kitex.mom.mes.service.impl.MesProductionShiftTimeService;
import com.kitex.mom.mes.service.impl.MesProductionTimeService;
import com.kitex.mom.mes.service.impl.MesProductionTimeStandardComparisonService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/production-time")
public class MesProductionTimeController {

    private final MesProductionTimeService service;
    private final MesProductionTimeStandardComparisonService standardComparison;
    private final MesProductionShiftTimeService shiftTime;
    private final MesProductionPersonTimeService personTime;
    private final MesEquipmentRuntimeService equipmentRuntime;

    @GetMapping("/statistics")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<Result> statistics(Query query) {
        return R.ok(service.statistics(query));
    }

    /**
     * 查看实际区间按已接班或现行班历拆分的只读工时，沿用原派工统计权限。
     * @param query 原工时范围与详情页码
     * @param bucketKey 可选班次桶，只限制当前来源证据页
     */
    @GetMapping("/shift-statistics")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<MesProductionShiftTimeDTO.Result> shiftStatistics(Query query,
            @RequestParam(value = "bucketKey", required = false) String bucketKey) {
        return R.ok(shiftTime.statistics(query, bucketKey));
    }

    /** 复核岗位按原人员和可选班次查工时；人员与申报明细分别分页。 */
    @GetMapping("/person-statistics")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesLabor:review')")
    public R<MesProductionPersonTimeDTO.Result> personStatistics(Query query,
            @RequestParam(value = "bucketKey", required = false) String bucketKey,
            @RequestParam(value = "personKey", required = false) String personKey,
            @RequestParam(value = "personPage", defaultValue = "1") int personPage,
            @RequestParam(value = "personSize", defaultValue = "20") int personSize) {
        return R.ok(personTime.statistics(query, bucketKey, personKey, personPage, personSize));
    }

    /** 核原派工生产段的设备运行和停机机时，可沿所选生产段回查网关观察。 */
    @GetMapping("/equipment-statistics")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show')")
    public R<MesEquipmentRuntimeDTO.View> equipmentStatistics(Query query,
            @RequestParam(value = "segmentId", required = false) Long segmentId) {
        return R.ok(equipmentRuntime.statistics(query, segmentId));
    }

    /** 单张原派工工时对照，同时沿用派工工时及原工单工程标准的读取权限。 */
    @GetMapping("/standard-comparison")
    @PreAuthorize("@pms.hasPermission('mesTaskArrange:show') and @pms.hasPermission('mesTask:show')")
    public R<StandardComparison> standardComparison(Query query) {
        return R.ok(standardComparison.compare(query));
    }
}
