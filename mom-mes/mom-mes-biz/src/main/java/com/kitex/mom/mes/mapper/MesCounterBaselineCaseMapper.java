package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.dto.MesCounterBaselineReportDTO;
import com.kitex.mom.mes.entity.MesCounterBaselineCase;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 累计计数基线申请及其派工在两次交接之间的接管报工查询。 */
@Mapper
public interface MesCounterBaselineCaseMapper extends MomBaseMapper<MesCounterBaselineCase> {

    /**
     * 读取指定派工自上次批准边界后、至本次边界的接管报工。原登记量保留冲销历史，按单位独立汇总。
     * 首次建基线时 previous 为空，来源仍须落在目标租户、工厂和派工。
     */
    @Select("""
            <script>
            SELECT DISTINCT report_unit AS unit,
                   CAST(count(*) OVER (PARTITION BY report_unit) AS varchar) AS report_count,
                   CASE WHEN nullif(trim(report_unit),'') IS NOT NULL
                              AND count(report_num) OVER (PARTITION BY report_unit) = count(*) OVER (PARTITION BY report_unit)
                        THEN CAST(sum(report_num) OVER (PARTITION BY report_unit) AS varchar) END AS original_quantity,
                   CAST(first_value(id) OVER (PARTITION BY report_unit ORDER BY report_time DESC, id DESC)
                        AS varchar) AS last_report_id
            FROM mom_mes.mes_task_report
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND arrange_code=#{arrange} AND del_flag='0'
              AND type IN ('MANUAL','API') AND nullif(trim(manual_override_reason),'') IS NOT NULL
              AND execution_kind IS DISTINCT FROM 'ROUTE_RETURN' AND report_time &lt; #{boundary}
            <if test="previous != null">AND report_time &gt;= #{previous}</if>
            ORDER BY unit
            </script>
            """)
    List<MesCounterBaselineReportDTO.Takeover> manualReports(@Param("tenant") Long tenant,
            @Param("factory") String factory, @Param("arrange") String arrange,
            @Param("previous") LocalDateTime previous, @Param("boundary") LocalDateTime boundary);
}
