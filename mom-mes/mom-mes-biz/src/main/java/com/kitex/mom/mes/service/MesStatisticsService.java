package com.kitex.mom.mes.service;

import com.kitex.mom.mes.dto.MesOrderVO;
import com.kitex.mom.mes.dto.MesTaskProcessVO;
import com.kitex.mom.mes.dto.ProcessDefectRateDTO;
import com.kitex.mom.mes.dto.WorkOrderStatisticsDTO;
import com.kitex.mom.mes.enums.TimeRangeEnum;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 生产看板
 *
 * @author kitex
 * @since 2025-04-07
 */
public interface MesStatisticsService {

    /**
     * 出货订单数据
     *
     * @return
     */
    List<MesOrderVO> getOrderList(String startTime, String endTime);

    /**
     * 按计划结束日期统计到期工单的当前执行状态。
     *
     * @param range 规范化的本地时间范围
     * @return 工单数量统计数据列表
     */
    List<WorkOrderStatisticsDTO> getWorkOrderStatistics(MesStatisticsRange range);

    /** 兼容原按预设或自定义时刻区间的工单统计调用。 */
    default List<WorkOrderStatisticsDTO> getWorkOrderStatistics(TimeRangeEnum timeRange, LocalDateTime startTime,
                                                                LocalDateTime endTime) {
        return getWorkOrderStatistics(MesStatisticsRange.from(timeRange, startTime, endTime));
    }

    /**
     * 按工序任务创建时间筛选当前累计 GOOD、NG，按节点、物料及原计量单位分别计算不良率。
     * 报工原件与工程冻结依据不一致时，返回待核任务数。
     *
     * @param range 规范化的本地时间范围
     * @param limit     返回数量限制
     * @return 工序不良率排名数据列表
     */
    List<ProcessDefectRateDTO> getProcessDefectRateRanking(MesStatisticsRange range, Integer limit);

    /** 兼容原按预设或自定义时刻区间的工序不良率排名调用。 */
    default List<ProcessDefectRateDTO> getProcessDefectRateRanking(TimeRangeEnum timeRange, LocalDateTime startTime,
                                                                   LocalDateTime endTime, Integer limit) {
        return getProcessDefectRateRanking(MesStatisticsRange.from(timeRange, startTime, endTime), limit);
    }

    /**
     * 按工序任务创建时间筛选其当前累计良品数量。
     *
     * @param range 规范化的本地时间范围
     * @return 工序累计良品数量
     */
    Map<String, Object> getProductNum(MesStatisticsRange range);

    /** 兼容原按预设或自定义时刻区间的工序良品数调用。 */
    default Map<String, Object> getProductNum(TimeRangeEnum timeRange, LocalDateTime startTime, LocalDateTime endTime) {
        return getProductNum(MesStatisticsRange.from(timeRange, startTime, endTime));
    }

    /**
     * 按工单创建时间统计生产工单数。
     *
     * @param range 规范化的本地时间范围
     * @return 生产工单数统计数据
     */
    Map<String, Object> getTaskNum(MesStatisticsRange range);

    /** 兼容原按预设或自定义时刻区间的生产工单数调用。 */
    default Map<String, Object> getTaskNum(TimeRangeEnum timeRange, LocalDateTime startTime, LocalDateTime endTime) {
        return getTaskNum(MesStatisticsRange.from(timeRange, startTime, endTime));
    }

    /**
     * 按工序任务创建时间统计当前在制工序任务数。
     *
     * @param range 规范化的本地时间范围
     * @return 在制工序任务数统计数据
     */
    Map<String, Object> getWipNum(MesStatisticsRange range);

    /** 兼容原按预设或自定义时刻区间的在制工序任务数调用。 */
    default Map<String, Object> getWipNum(TimeRangeEnum timeRange, LocalDateTime startTime, LocalDateTime endTime) {
        return getWipNum(MesStatisticsRange.from(timeRange, startTime, endTime));
    }

    /**
     * 按工序任务创建时间筛选其当前累计不良数量。
     *
     * @param range 规范化的本地时间范围
     * @return 不良品数统计数据
     */
    Map<String, Object> getBadNum(MesStatisticsRange range);

    /** 兼容原按预设或自定义时刻区间的不良品数调用。 */
    default Map<String, Object> getBadNum(TimeRangeEnum timeRange, LocalDateTime startTime, LocalDateTime endTime) {
        return getBadNum(MesStatisticsRange.from(timeRange, startTime, endTime));
    }

    /**
     * 按工单创建时间筛选并返回当前进度。
     *
     * @param range 规范化的本地时间范围
     * @param limit 返回数量限制，省略时返回至多十条
     * @return 工单实时进度列表
     */
    List<MesTaskProcessVO> getTaskProgressList(MesStatisticsRange range, Integer limit);

    /** 兼容原按预设或自定义时刻区间的工单进度调用。 */
    default List<MesTaskProcessVO> getTaskProgressList(TimeRangeEnum timeRange, LocalDateTime startTime,
                                                      LocalDateTime endTime, Integer limit) {
        return getTaskProgressList(MesStatisticsRange.from(timeRange, startTime, endTime), limit);
    }
}
