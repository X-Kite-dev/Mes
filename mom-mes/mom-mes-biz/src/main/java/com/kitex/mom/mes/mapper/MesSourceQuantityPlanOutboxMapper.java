package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesSourceQuantityPlanOutboxEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

@Mapper
public interface MesSourceQuantityPlanOutboxMapper
        extends BaseMapper<MesSourceQuantityPlanOutboxEntity> {
    /** 只有相同真实原报工的正向通知已在 MES 确认，才开放独立逆向投递。 */
    String UNQUALIFIED_REVERSE_READY = """
            EXISTS (
                SELECT 1 FROM mom_mes.mes_task_report_unqualified report
                JOIN mom_mes.mes_source_quantity_plan_outbox positive
                    ON (positive.tenant_id, positive.factory_code, positive.request_id)
                        = (report.tenant_id, report.factory_code, 'UNQUALIFIED-REPORT:' || report.request_id)
                WHERE report.tenant_id = candidate.tenant_id
                  AND report.factory_code = candidate.factory_code
                  AND report.task_code = candidate.task_code
                  AND report.id = CASE
                      WHEN candidate.request_id ~ '^UNQUALIFIED-REVERSE:[1-9][0-9]{0,18}:[1-9][0-9]{0,18}$'
                           AND (length(split_part(candidate.request_id, ':', 2)) < 19
                                OR split_part(candidate.request_id, ':', 2) <= '9223372036854775807')
                      THEN CAST(split_part(candidate.request_id, ':', 2) AS bigint)
                  END
                  AND report.del_flag = '0'
                  AND positive.task_id = candidate.task_id AND positive.task_code = candidate.task_code
                  AND positive.status = 'RECEIVED' AND positive.received_at IS NOT NULL
            )
            """;

    @Select("SELECT mom_mes.mom_source_quantity_plan_outbox_ready_v1()")
    Integer schemaVersion();

    @Select(
            "SELECT * FROM mom_mes.mes_source_quantity_plan_outbox WHERE tenant_id=#{tenant} AND"
                    + " factory_code=#{factory} AND request_id=#{request} LIMIT 2")
    List<MesSourceQuantityPlanOutboxEntity> original(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("request") String request);

    @Select(
            "SELECT * FROM mom_mes.mes_source_quantity_plan_outbox WHERE tenant_id=#{tenant} AND"
                    + " factory_code=#{factory} AND id=#{id} FOR UPDATE")
    MesSourceQuantityPlanOutboxEntity locked(
            @Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

    /** 候选过滤避免一批尚待正向确认的逆向消息挤占其他工单。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT candidate.id, candidate.tenant_id, candidate.factory_code
            FROM mom_mes.mes_source_quantity_plan_outbox candidate
            WHERE candidate.status IN ('PENDING','RETRY_WAIT') AND candidate.next_attempt_at <= #{now}
              AND (candidate.request_id NOT LIKE 'UNQUALIFIED-REVERSE:%' OR
            """ + UNQUALIFIED_REVERSE_READY + """
              )
            ORDER BY candidate.next_attempt_at, candidate.id LIMIT 50
            """)
    List<MesSourceQuantityPlanOutboxEntity> due(@Param("now") Date now);

    /** 工作线程锁定逆向待发后再次核正向结果，覆盖直接重试及独立调度。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT EXISTS (
                SELECT 1 FROM mom_mes.mes_source_quantity_plan_outbox candidate
                WHERE candidate.tenant_id = #{tenant} AND candidate.factory_code = #{factory}
                  AND candidate.id = #{id} AND candidate.request_id LIKE 'UNQUALIFIED-REVERSE:%'
                  AND
            """ + UNQUALIFIED_REVERSE_READY + ")")
    boolean unqualifiedReverseReady(
            @Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

    @Update(
            "UPDATE mom_mes.mes_source_quantity_plan_outbox SET"
                    + " status=#{row.status},attempt_count=#{row.attemptCount},next_attempt_at=#{row.nextAttemptAt},received_at=#{row.receivedAt},last_error=#{row.lastError}"
                    + " WHERE id=#{row.id} AND tenant_id=#{row.tenantId} AND"
                    + " factory_code=#{row.factoryCode} AND attempt_count=#{previous} AND status IN"
                    + " ('PENDING','RETRY_WAIT')")
    int progress(
            @Param("row") MesSourceQuantityPlanOutboxEntity row, @Param("previous") long previous);

    @Select(
            "SELECT"
                    + " id,tenant_id,factory_code,request_id,task_id,task_code,status,attempt_count,next_attempt_at,created_at,received_at,last_error"
                    + " FROM mom_mes.mes_source_quantity_plan_outbox WHERE tenant_id=#{tenant} AND"
                    + " factory_code=#{factory} AND task_id=#{taskId} AND id>#{after} ORDER BY id LIMIT"
                    + " #{limit}")
    List<MesSourceQuantityPlanOutboxEntity> page(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("taskId") Long taskId,
            @Param("after") Long after,
            @Param("limit") int limit);
}
