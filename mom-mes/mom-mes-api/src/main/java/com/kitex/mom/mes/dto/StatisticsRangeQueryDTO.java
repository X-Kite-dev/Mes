package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 生产看板统计查询的预设时间范围或成对自定义边界。
 */
@Data
public class StatisticsRangeQueryDTO {

    /** 时间范围枚举值，省略时查询本月。 */
    @Schema(description = "时间范围，省略时查询本月")
    private String timeRange;

    /** 自定义首日，包含该日，仅与末日成对使用。 */
    @Schema(description = "自定义首日，与 endDate 成对使用，仅支持 CUSTOM", example = "2026-12-01")
    @DateTimeFormat(pattern = "uuuu-MM-dd")
    private LocalDate startDate;

    /** 自定义末日，包含该日，仅与首日成对使用。 */
    @Schema(description = "自定义末日，含整日，与 startDate 成对使用", example = "2026-12-03")
    @DateTimeFormat(pattern = "uuuu-MM-dd")
    private LocalDate endDate;

    /** 兼容原自定义起始时刻，可与结束时刻使用等值边界。 */
    @Schema(description = "旧版自定义起始时刻，与 endTime 成对使用", example = "2026-12-01 08:00:00")
    @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime startTime;

    /** 兼容原自定义结束时刻，查询包含该时刻。 */
    @Schema(description = "旧版自定义结束时刻，含该时刻，与 startTime 成对使用", example = "2026-12-03 17:00:00")
    @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime endTime;
}
