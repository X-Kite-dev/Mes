package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesDispatchDeviceReadinessDTO.FirstReport;
import com.kitex.mom.mes.dto.MesDispatchDeviceReadinessDTO.RepairOutput;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.service.MesExecutionTemplateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 从维修停工账、连续加工时段和设备门回执回读同一派工的复产结果。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MesDispatchRepairOutputReader {

    private final NamedParameterJdbcTemplate jdbc;
    private final MesExecutionTemplateService templates;

    /**
     * @param dispatch 入口已核对实名租户、工厂、工单和报工权限的原派工
     * @return 最近一次维修停工后的原报工和当前可报量；没有该设备的停工账时为空
     */
    public RepairOutput read(MesTaskArrangeEntity dispatch) {
        if (dispatch.getPlannedDeviceCode() == null) {
            return null;
        }
        var params = new MapSqlParameterSource("tenant", dispatch.getTenantId())
                .addValue("factory", dispatch.getFactoryCode()).addValue("id", dispatch.getId())
                .addValue("arrange", dispatch.getCode()).addValue("device", dispatch.getPlannedDeviceCode())
                .addValue("task", dispatch.getTaskCode()).addValue("operation", dispatch.getProduceTaskCode());
        // 设备事件以采集时刻归段，人工报工以服务端设备门时刻归段。冲销保留原首笔身份。
        var rows = jdbc.query("""
                WITH stop AS (
                    SELECT stop_time FROM mom_mes.mes_repair_arrange_stop
                    WHERE tenant_id=:tenant AND factory_code=:factory AND arrange_id=:id
                      AND arrange_code=:arrange AND device_code=:device AND del_flag='0'
                    ORDER BY stop_time DESC, id DESC LIMIT 1
                ), runs AS (
                    SELECT s.start_time, s.end_time FROM mom_mes.mes_task_execution_segment s
                    JOIN stop ON s.start_time >= stop.stop_time
                    WHERE s.tenant_id=:tenant AND s.factory_code=:factory AND s.arrange_id=:id
                      AND s.arrange_code=:arrange AND s.device_code=:device AND s.task_code=:task
                      AND s.produce_task_code=:operation AND s.segment_type='RUN' AND s.del_flag='0'
                      AND (s.status='OPEN' AND s.end_time IS NULL OR s.status='CLOSED'
                           AND s.end_time>s.start_time AND s.close_reason<>'LEGACY_GAP')
                )
                SELECT stop.stop_time, resume.start_time, first_report.* FROM stop
                CROSS JOIN (SELECT min(start_time) AS start_time FROM runs) resume
                LEFT JOIN LATERAL (
                    SELECT r.id, r.device_gate_check_time, r.report_num, r.effective_report_num, r.report_unit, r.status
                    FROM mom_mes.mes_task_report r
                    CROSS JOIN LATERAL (VALUES (
                        CASE WHEN r.type='AUTO' THEN r.source_event_time ELSE r.device_gate_check_time END
                    )) occurrence(business_time)
                    WHERE r.tenant_id=:tenant AND r.factory_code=:factory AND r.arrange_code=:arrange
                      AND r.task_code=:task AND r.produce_task_code=:operation AND r.device_code=:device
                      AND r.del_flag='0' AND r.device_gate_allowed IS TRUE
                      AND r.device_gate_stage IN ('REPORT','AUTO_REPORT')
                      AND r.device_gate_check_time>=resume.start_time
                      AND EXISTS (SELECT 1 FROM runs
                          WHERE occurrence.business_time >= runs.start_time
                            AND (runs.end_time IS NULL OR occurrence.business_time < runs.end_time))
                    ORDER BY r.device_gate_check_time, r.id LIMIT 1
                ) first_report ON true
                """, params, (rs, row) -> {
            String reportId = rs.getString("id");
            FirstReport first = reportId == null ? null : new FirstReport(reportId,
                    rs.getObject("device_gate_check_time", LocalDateTime.class), decimal(rs.getBigDecimal("report_num")),
                    decimal(rs.getBigDecimal("effective_report_num")), rs.getString("report_unit"), rs.getString("status"));
            return new RepairOutput(rs.getObject("stop_time", LocalDateTime.class),
                    rs.getObject("start_time", LocalDateTime.class), null, first);
        });
        if (rows.isEmpty()) {
            return null;
        }
        var evidence = rows.get(0);
        return new RepairOutput(evidence.stoppedAt(), evidence.resumedAt(), remaining(dispatch), evidence.firstReport());
    }

    /** 策略或数量待核时仍可查看真实停复工和首笔报工；正式报工继续执行完整契约校验。 */
    private String remaining(MesTaskArrangeEntity dispatch) {
        if (dispatch.getNoticeNum() == null || dispatch.getCompleteNum() == null) {
            return null;
        }
        try {
            return decimal(templates.contract(dispatch).getRemainingQuantity());
        } catch (CheckedException ex) {
            log.warn("原派工剩余量待核，派工主键={}，原因={}", dispatch.getId(), ex.getMessage());
            return null;
        }
    }

    private static String decimal(BigDecimal quantity) {
        return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
    }
}
