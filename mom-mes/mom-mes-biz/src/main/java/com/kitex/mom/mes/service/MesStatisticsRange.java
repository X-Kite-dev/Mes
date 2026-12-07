package com.kitex.mom.mes.service;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.StatisticsRangeQueryDTO;
import com.kitex.mom.mes.enums.TimeRangeEnum;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 生产看板共用的本地统计时间窗，保留日历日至次日零点和旧时刻区间的不同末端条件。
 */
public final class MesStatisticsRange {

    private final LocalDateTime start;
    private final LocalDateTime end;
    private final boolean endExclusive;

    private MesStatisticsRange(LocalDateTime start, LocalDateTime end, boolean endExclusive) {
        this.start = start;
        this.end = end;
        this.endExclusive = endExclusive;
    }

    /**
     * 规范化看板查询。日期仅供 CUSTOM 成对使用且不可与旧时刻混用。
     *
     * @param query 看板请求中的时间范围及可选自定义边界
     * @return 可直接绑定本地时间戳列的查询范围
     * @throws CheckedException 时间边界缺失、混用或倒置
     */
    public static MesStatisticsRange from(StatisticsRangeQueryDTO query) {
        try {
            return resolve(TimeRangeEnum.fromValue(query.getTimeRange()), query.getStartTime(), query.getEndTime(),
                    query.getStartDate(), query.getEndDate());
        } catch (IllegalArgumentException exception) {
            throw new CheckedException(exception.getMessage(), exception);
        }
    }

    /**
     * 规范化旧 Java 调用的预设或自定义时刻区间，兼容包含原结束时刻的查询。
     *
     * @param timeRange 时间范围
     * @param startTime 自定义起始时刻
     * @param endTime 自定义结束时刻
     * @return 可直接绑定本地时间戳列的查询范围
     * @throws IllegalArgumentException 时间范围无效、时刻缺失或倒置
     */
    public static MesStatisticsRange from(TimeRangeEnum timeRange, LocalDateTime startTime, LocalDateTime endTime) {
        return resolve(timeRange, startTime, endTime, null, null);
    }

    private static MesStatisticsRange resolve(TimeRangeEnum timeRange, LocalDateTime startTime, LocalDateTime endTime,
                                              LocalDate startDate, LocalDate endDate) {
        if ((startDate == null) != (endDate == null) || (startTime == null) != (endTime == null)) {
            throw new IllegalArgumentException("统计开始与结束边界必须成对提供");
        }
        if (startDate != null) {
            if (timeRange != TimeRangeEnum.CUSTOM || startTime != null) {
                throw new IllegalArgumentException("自定义日期仅支持 CUSTOM，且不能与自定义时刻混用");
            }
            return calendarDays(startDate, endDate);
        }
        if (timeRange == TimeRangeEnum.CUSTOM) {
            if (startTime == null) {
                throw new IllegalArgumentException("自定义统计须提供开始与结束边界");
            }
            if (endTime.isBefore(startTime)) {
                throw new IllegalArgumentException("统计结束时间不能早于开始时间");
            }
            return new MesStatisticsRange(startTime, endTime, false);
        }
        if (timeRange == null) {
            throw new IllegalArgumentException("请选择统计时间范围");
        }
        // 同一个今日基准用于两端，避免请求恰在午夜处得到两组不同预设日期。
        LocalDate today = LocalDate.now();
        return calendarDays(timeRange.getStartTime(today).toLocalDate(), timeRange.getEndTime(today).toLocalDate());
    }

    private static MesStatisticsRange calendarDays(LocalDate firstDate, LocalDate lastDate) {
        if (lastDate.isBefore(firstDate) || LocalDate.MAX.equals(lastDate)) {
            throw new IllegalArgumentException("统计日期范围不合法");
        }
        // 直接比较下日零点，避免末日最大纳秒在数据库精度下进位。
        return new MesStatisticsRange(firstDate.atStartOfDay(), lastDate.plusDays(1).atStartOfDay(), true);
    }

    /** 查询包含的起始本地时刻。 */
    public LocalDateTime start() {
        return start;
    }

    /** 依 endExclusive 决定是否包含的结束本地时刻。 */
    public LocalDateTime end() {
        return end;
    }

    /** 日历日范围的结束时刻为次日零点，判断时应排除。 */
    public boolean endExclusive() {
        return endExclusive;
    }

    /** 统计图表展示的最后一个日期。 */
    public LocalDate lastDate() {
        if (endExclusive) {
            return end.toLocalDate().minusDays(1);
        }
        return end.toLocalDate();
    }
}
