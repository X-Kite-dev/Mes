package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesAutoReportRuleEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.util.MesWorksiteTriggerProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** 按原派工的加工时段与人工接管记录核定设备读数归属，供报工、基线交接和规则启用共用。 */
@Service
@RequiredArgsConstructor
public class MesDeviceSamplingWindow {

    private final NamedParameterJdbcTemplate jdbc;

    /**
     * 采集时刻须落在唯一真实 RUN 段的左闭右开区间。累计增量的前后读数须来自同一段。
     * 校准只接受当前加工段的读数。尚无任何切段或维修停工记录的历史派工保留首次开工口径。
     * @param dispatch 从实际租户与工厂读取的派工
     * @param sampledAt 设备原始采集时间
     * @param previousAt 计算累计增量时的上一读数时刻，独立事件或交接锚点为空
     * @param baseline 是否正在建立复工后的累计读数锚点
     */
    public void require(MesTaskArrangeEntity dispatch, LocalDateTime sampledAt, LocalDateTime previousAt,
            boolean baseline) {
        if (dispatch == null || dispatch.getId() == null || dispatch.getTenantId() == null
                || StrUtil.hasBlank(dispatch.getFactoryCode(), dispatch.getCode(), dispatch.getTaskCode(),
                        dispatch.getProduceTaskCode(), dispatch.getPlannedDeviceCode())) {
            throw new CheckedException("缺少原派工、工序或设备身份，无法核对设备读数");
        }
        MesWorksiteTriggerProjection.requireDeviceEventStart(dispatch, sampledAt);
        if (baseline) {
            requireAfterManualTakeover(dispatch.getTenantId(), dispatch.getFactoryCode(), dispatch.getCode(), sampledAt);
        }
        var params = new MapSqlParameterSource("tenant", dispatch.getTenantId())
                .addValue("factory", dispatch.getFactoryCode()).addValue("id", dispatch.getId())
                .addValue("arrange", dispatch.getCode()).addValue("task", dispatch.getTaskCode())
                .addValue("operation", dispatch.getProduceTaskCode()).addValue("device", dispatch.getPlannedDeviceCode())
                .addValue("sampled", sampledAt);
        Window window = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM mom_mes.mes_task_execution_segment
                        WHERE tenant_id=:tenant AND factory_code=:factory AND arrange_id=:id AND del_flag='0')
                       OR EXISTS (SELECT 1 FROM mom_mes.mes_repair_arrange_stop
                        WHERE tenant_id=:tenant AND factory_code=:factory AND arrange_id=:id AND del_flag='0')
                       AS has_history,
                       count(*) AS matches, min(start_time) AS started, min(status) AS status
                FROM mom_mes.mes_task_execution_segment
                WHERE tenant_id=:tenant AND factory_code=:factory AND arrange_id=:id AND del_flag='0'
                  AND arrange_code=:arrange AND task_code=:task AND produce_task_code=:operation
                  AND device_code=:device AND segment_type='RUN' AND start_time<=:sampled
                  AND (status='OPEN' AND end_time IS NULL OR
                       status='CLOSED' AND end_time>:sampled AND close_reason<>'LEGACY_GAP')
                """, params, (rs, row) -> new Window(rs.getBoolean("has_history"), rs.getInt("matches"),
                        rs.getObject("started", LocalDateTime.class), rs.getString("status")));
        if (!window.hasHistory()) {
            return;
        }
        if (window.matches() != 1 || (baseline && !"OPEN".equals(window.status()))) {
            throw new CheckedException("设备读数未落在可核实的加工时段，请核对原采集时间与派工停复工记录");
        }
        if (previousAt != null && previousAt.isBefore(window.start())) {
            throw new CheckedException("累计读数跨越派工停复工，请用复工后原读数办理基线交接");
        }
    }

    /**
     * 自动工位人工或集成接管时，只检查实际设备、工位和本派工已绑定的累计规则。
     * 调用方已锁派工。启用方也须先锁同一派工，避免边启用边补报。
     */
    public void requireCounterStoppedForTakeover(MesTaskArrangeEntity dispatch) {
        if (StrUtil.isBlank(dispatch.getPlannedDeviceCode())) {
            return;
        }
        var params = dispatchScope(dispatch.getTenantId(), dispatch.getFactoryCode(), dispatch.getCode())
                .addValue("device", dispatch.getPlannedDeviceCode()).addValue("route", dispatch.getRouteCode())
                .addValue("site", dispatch.getActualWorksiteCode());
        var rules = jdbc.queryForList("""
                SELECT rule_code FROM mom_mes.mes_auto_report_rule
                WHERE tenant_id=:tenant AND factory_code=:factory AND counter_arrange_code=:arrange
                  AND device_code=:device AND quantity_mode='CUMULATIVE' AND enabled=true AND del_flag='0'
                  AND (nullif(trim(route_code),'') IS NULL OR route_code=:route)
                  AND (nullif(trim(worksite_code),'') IS NULL OR worksite_code=:site)
                ORDER BY rule_code LIMIT 1
                """, params, String.class);
        if (!rules.isEmpty()) {
            throw new CheckedException("请先在设备自动报工中停用累计规则 " + rules.get(0) + "，再提交本派工的接管报工");
        }
    }

    /**
     * 在规则事务内锁定其基线派工，再检查已批准的读数能否用于恢复计量。
     * 实际接管报工和启用决定串行，持有派工锁的人员只读规则，不反向等待规则锁。
     */
    public void requireCounterActivation(MesAutoReportRuleEntity rule, LocalDateTime boundary) {
        var scope = dispatchScope(rule.getTenantId(), rule.getFactoryCode(), rule.getCounterArrangeCode());
        var dispatches = jdbc.queryForList("""
                SELECT id FROM mom_mes.mes_task_arrange
                WHERE tenant_id=:tenant AND factory_code=:factory AND code=:arrange AND del_flag='0'
                FOR UPDATE
                """, scope, Long.class);
        if (dispatches.size() != 1) {
            throw new CheckedException("累计计数原派工未唯一匹配，请核实当前工厂和基线交接单");
        }
        requireAfterManualTakeover(rule.getTenantId(), rule.getFactoryCode(), rule.getCounterArrangeCode(), boundary);
    }

    /**
     * 恢复计数的真实读数必须晚于本派工最后一笔接管产出。冲销只改产量账，不能倒拨设备物理边界。
     * @param boundary 申请或已批准的边界事件采集时刻；使用原事件时间，不采用审批时间
     */
    public void requireAfterManualTakeover(Long tenant, String factory, String arrange, LocalDateTime boundary) {
        if (boundary == null) {
            throw new CheckedException("累计计数缺少基线采集时刻，请核对原基线交接单");
        }
        var reports = jdbc.query("""
                SELECT id, report_time FROM mom_mes.mes_task_report
                WHERE tenant_id=:tenant AND factory_code=:factory AND arrange_code=:arrange AND del_flag='0'
                  AND type IN ('MANUAL','API') AND nullif(trim(manual_override_reason),'') IS NOT NULL
                  AND execution_kind IS DISTINCT FROM 'ROUTE_RETURN'
                  AND (report_time IS NULL OR report_time>=:boundary)
                ORDER BY report_time DESC NULLS FIRST, id DESC LIMIT 1
                """, dispatchScope(tenant, factory, arrange).addValue("boundary", boundary),
                (rs, row) -> new TakeoverReport(rs.getLong("id"), rs.getObject("report_time", LocalDateTime.class)));
        if (!reports.isEmpty()) {
            TakeoverReport report = reports.get(0);
            if (report.registeredAt() == null) {
                throw new CheckedException("接管报工 " + report.id() + " 缺少登记时间，请先核实原报工记录");
            }
            throw new CheckedException("请核对派工 " + arrange + " 的接管报工 " + report.id()
                    + "，使用最后一笔接管报工登记之后的实际读数办理基线交接");
        }
    }

    private MapSqlParameterSource dispatchScope(Long tenant, String factory, String arrange) {
        return new MapSqlParameterSource("tenant", tenant).addValue("factory", factory).addValue("arrange", arrange);
    }

    private record TakeoverReport(long id, LocalDateTime registeredAt) {
    }

    private record Window(boolean hasHistory, int matches, LocalDateTime start, String status) {
    }
}
