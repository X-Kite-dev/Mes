package com.kitex.mom.mes.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.GanttResultDTO;
import com.kitex.mom.mes.dto.MesProduceTaskLocationQuery;
import com.kitex.mom.mes.dto.RouteProcessDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.service.MesProduceTaskService;
import com.kitex.mom.mes.service.impl.MesProduceTaskLookup;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 工序任务查询、原工单下钻及排产视图。 */
@Tag(description = "mesProduceTask", name = "工序任务")
@RestController
@RequestMapping("/mesProduceTask")
@RequiredArgsConstructor
public class MesProduceTaskController {

    private final MesProduceTaskService service;
    private final MesProduceTaskLookup lookup;

    /**
     * 按提交的筛选分页。原单链接额外核定实际组织和精确身份。
     *
     * @param pageParam 分页参数
     * @param query 普通筛选条件
     * @param location 可空的精确定位参数
     * @return 普通分页或带原单回执的分页
     */
    @Operation(summary = "工序任务分页")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<?> page(Page<MesProduceTaskEntity> pageParam, MesProduceTaskEntity query,
                     @ModelAttribute MesProduceTaskLocationQuery location) {
        return R.ok(lookup.page(pageParam, query, location));
    }

    @Operation(summary = "排产发布列表", description = "排产发布列表")
    @GetMapping("/list")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<List<MesProduceTaskEntity>> queryList(MesProduceTaskEntity query) {
        return R.ok(service.queryList(query));
    }

    /** 生产工单详情读取已授权原单的工序及其实际数量进度。 */
    @Operation(summary = "查询原生产工单的工序进度")
    @GetMapping("/processList")
    @PreAuthorize("@pms.hasPermission('mesTask:show','mesProduceTask:show')")
    public R<List<RouteProcessDTO>> queryProcessList(@RequestParam("taskCode") String taskCode,
                                                       @RequestParam(required = false) String taskId,
                                                       @RequestParam(required = false) String sourceTenant,
                                                       @RequestParam(required = false) String sourceFactory) {
        return R.ok(service.queryProcessList(taskCode, taskId, sourceTenant, sourceFactory));
    }


    /**
     * 按相同筛选统计各状态数量。定位模式下返回服务端实际核定的原单身份。
     *
     * @param query 普通筛选条件，当前状态页签不参与分组前的过滤
     * @param location 可空的精确定位参数
     * @return 各状态的条数，定位时附回执
     */
    @Operation(summary = "按筛选统计工序任务状态数量")
    @GetMapping("/getCount")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<?> getCount(MesProduceTaskEntity query, @ModelAttribute MesProduceTaskLocationQuery location) {
        return R.ok(lookup.counts(query, location));
    }

    /** 从有权限的实际工厂按原主键查询，供 PDA 等原详情入口使用。 */
    @Operation(summary = "按原主键查询工序任务详情")
    @GetMapping("/findById")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<MesProduceTaskEntity> findById(@RequestParam Long id) {
        return R.ok(lookup.detail(id));
    }

    @Operation(summary = "排产发布甘特图", description = "排产发布甘特图")
    @GetMapping("/getGanttList")
    @PreAuthorize("@pms.hasPermission('mesProduceTask:show')")
    public R<GanttResultDTO> getGanttList(MesProduceTaskEntity query) {
        return R.ok(service.getGanttList(query));
    }


}
