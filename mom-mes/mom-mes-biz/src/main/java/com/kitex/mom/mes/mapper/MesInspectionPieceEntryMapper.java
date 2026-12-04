package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesInspectionPieceEntryDTO.ReworkAttempt;
import com.kitex.mom.mes.entity.MesWorkpieceTimeSessionEntity;

import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface MesInspectionPieceEntryMapper {
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(
            "SELECT s.* FROM mom_mes.mes_workpiece_entry_source e JOIN"
                    + " mom_mes.mes_workpiece_time_session s ON s.id=e.session_id AND"
                    + " s.tenant_id=e.tenant_id AND s.factory_code=e.factory_code AND"
                    + " s.arrange_id=e.arrange_id WHERE s.tenant_id=#{tenant} AND"
                    + " s.factory_code=#{factory} AND s.task_code=#{order} AND"
                    + " s.produce_task_code=#{operation} AND s.identifier_type='SN' AND"
                    + " s.identifier=#{identifier} AND s.del_flag='0' ORDER BY s.id LIMIT 2")
    List<MesWorkpieceTimeSessionEntity> candidates(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("order") String order,
            @Param("operation") String operation,
            @Param("identifier") String identifier);

    /** 原报检命令只查首轮工件来源，后续返工复检按本身的版本收件关联。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT s.* FROM mom_mes.mes_workpiece_entry_source e
            JOIN mom_mes.mes_workpiece_time_session s
              ON (s.tenant_id,s.factory_code,s.arrange_id,s.id)=(e.tenant_id,e.factory_code,e.arrange_id,e.session_id)
            WHERE s.tenant_id=#{tenant} AND s.factory_code=#{factory} AND s.task_code=#{order}
              AND s.produce_task_code=#{operation} AND s.identifier_type='SN' AND s.identifier=#{identifier}
              AND s.completion_version=0 AND s.del_flag='0' ORDER BY s.id LIMIT 2
            """)
    List<MesWorkpieceTimeSessionEntity> initialCandidates(@Param("tenant") Long tenant,
            @Param("factory") String factory, @Param("order") String order,
            @Param("operation") String operation, @Param("identifier") String identifier);

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT EXISTS (SELECT 1 FROM information_schema.routines
                WHERE routine_schema='mom_mes' AND routine_name='piece_rework_observation_scope_465')
            """)
    boolean reworkObservationInstalled();

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT CAST(completion_receipt_id AS text) AS completion_receipt_id,
                   CAST(report_id AS text) AS report_id, CAST(task_id AS text) AS task_id,
                   CAST(arrange_id AS text) AS arrange_id, task_code, produce_task_code, completion_version
            FROM mom_mes.piece_rework_observation_scope_465(#{tenant},#{factory},#{inspection},#{source},#{identifier})
            """)
    ReworkAttempt reworkAttempt(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("inspection") long inspection, @Param("source") String source,
            @Param("identifier") String identifier);

    /** 多个真实START返回歧义；显式会话只能在收件的同一报工轮次核对。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            <script>
            SELECT s.* FROM mom_mes.mes_workpiece_entry_source e
            JOIN mom_mes.mes_workpiece_time_session s
              ON (s.tenant_id,s.factory_code,s.arrange_id,s.id)=(e.tenant_id,e.factory_code,e.arrange_id,e.session_id)
            WHERE s.tenant_id=#{tenant} AND s.factory_code=#{factory}
              AND e.task_id=#{task} AND s.arrange_id=#{arrange}
              AND s.task_code=#{order} AND s.produce_task_code=#{operation}
              AND s.identifier_type='SN' AND s.identifier=#{identifier} AND s.del_flag='0'
            <if test="versioned">AND s.completion_version=#{version}</if>
            <if test="session != null">AND s.id=#{session}</if>
            ORDER BY s.id LIMIT 2
            </script>
            """)
    List<MesWorkpieceTimeSessionEntity> reworkCandidates(@Param("tenant") Long tenant,
            @Param("factory") String factory, @Param("task") long task, @Param("arrange") long arrange,
            @Param("order") String order, @Param("operation") String operation, @Param("identifier") String identifier,
            @Param("versioned") boolean versioned, @Param("version") int version, @Param("session") Long session);

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(
            "SELECT CAST(e.tenant_id AS varchar),e.factory_code,CAST(e.arrange_id AS"
                + " varchar),CAST(e.session_id AS varchar),CAST(e.operation_id AS"
                + " varchar),e.entry_raw,e.fingerprint,o.receipt_json,o.request_hash FROM"
                + " mom_mes.mes_workpiece_entry_source e LEFT JOIN"
                + " mom_mes.mes_workpiece_time_operation o ON o.id=e.operation_id AND"
                + " o.tenant_id=e.tenant_id AND o.factory_code=e.factory_code AND"
                + " o.arrange_id=e.arrange_id AND o.session_id=e.session_id AND o.action='START'"
                + " AND o.del_flag='0' WHERE e.tenant_id=#{tenant} AND e.factory_code=#{factory}"
                + " AND e.arrange_id=#{arrange} AND e.session_id=#{session}")
    MesWorkpieceTimeMapper.EntryRow original(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("arrange") Long arrange,
            @Param("session") Long session);
}
