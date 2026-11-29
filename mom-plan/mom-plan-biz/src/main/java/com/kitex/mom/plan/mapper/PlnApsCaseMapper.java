package com.kitex.mom.plan.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.plan.dto.PlnApsMesDispatchDTO;
import com.kitex.mom.plan.entity.PlnApsCaseEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 智能 APS 案件持久化入口。
 *
 * <p>状态推进必须经过案件领域服务，本 Mapper 不提供绕过状态机的批量状态修改。</p>
 */
@Mapper
public interface PlnApsCaseMapper extends MomBaseMapper<PlnApsCaseEntity> {

    /**
     * 按原发布号、下达单号或案件主键三选一读取来源。按案件读取时绑定当前情景与候选，
     * 有正式发布记录时还须匹配冻结指纹。只有已消费的 PLAN 审批可以提供 A3 发布号。
     * 已消费或已被情景引用的审批如果对不上原单，不得按历史单推断发布结果。
     * 在本组织内，历史下达仍可按自身主键查阅。最多取两行，由服务判断归属是否唯一。
     */
    @Select("""
            <script>
            SELECT cast(o.tenant_id AS varchar) AS "tenantId", o.factory_code AS "factoryCode",
                   cast(c.id AS varchar) AS "caseId", c.case_no AS "caseNo",
                   cast(o.id AS varchar) AS "outboxId", a.publish_request_id AS "publishRequestId"
            FROM mom_plan.pln_aps_mes_dispatch_outbox o
            JOIN mom_plan.pln_aps_case c
              ON c.id = o.case_id AND c.tenant_id = o.tenant_id AND c.factory_code = o.factory_code
             AND c.del_flag = '0'
            LEFT JOIN mom_plan.pln_scheduling_scenario s
              ON s.id = o.scenario_id AND s.tenant_id = o.tenant_id AND s.factory_code = o.factory_code
             AND s.del_flag = '0'
            LEFT JOIN mom_plan.pln_aps_a3_approval a
              ON a.id = s.agent_approval_id AND a.tenant_id = o.tenant_id AND a.factory_code = o.factory_code
             AND a.case_id = c.id AND a.scenario_id = s.id AND a.selected_task_id = o.selected_task_id
             AND a.approval_no = s.agent_approval_no AND a.publish_request_id = s.publish_request_id
             AND a.status = 'CONSUMED' AND a.consumed_time IS NOT NULL AND a.del_flag = '0'
             AND s.selected_task_id = o.selected_task_id AND s.publish_request_fingerprint = o.publication_fingerprint
             AND s.published_time IS NOT NULL
            <if test="caseId != null">
            LEFT JOIN mom_plan.pln_aps_a3_approval unmatched
              ON a.id IS NULL AND unmatched.tenant_id = o.tenant_id AND unmatched.factory_code = o.factory_code
             AND unmatched.case_id = c.id AND unmatched.scenario_id = o.scenario_id
             AND unmatched.selected_task_id = o.selected_task_id AND unmatched.del_flag = '0'
             AND (unmatched.status = 'CONSUMED' OR unmatched.id = s.agent_approval_id
                  OR unmatched.publish_request_id = s.publish_request_id)
            </if>
            WHERE o.tenant_id = #{tenantId} AND o.factory_code = #{factoryCode} AND o.del_flag = '0'
            <choose>
                <when test="caseId != null">
                    AND c.id = #{caseId} AND c.scenario_id = o.scenario_id AND c.selected_task_id = o.selected_task_id
                    AND (s.selected_task_id IS NULL OR s.selected_task_id = o.selected_task_id)
                    AND (
                        (s.selected_task_id = o.selected_task_id AND s.publish_request_fingerprint = o.publication_fingerprint
                         AND s.published_time IS NOT NULL)
                        OR (s.publish_request_fingerprint IS NULL AND s.publish_request_id IS NULL
                            AND s.agent_approval_id IS NULL AND s.agent_approval_no IS NULL)
                    )
                    AND unmatched.id IS NULL
                </when>
                <when test="outboxId != null">AND o.id = #{outboxId}</when>
                <otherwise>AND a.publish_request_id = #{publishRequestId}</otherwise>
            </choose>
            LIMIT 2
            </script>
            """)
    List<PlnApsMesDispatchDTO.Origin> findDispatchOrigins(@Param("tenantId") Long tenantId,
            @Param("factoryCode") String factoryCode, @Param("publishRequestId") String publishRequestId,
            @Param("outboxId") Long outboxId, @Param("caseId") Long caseId);

    /**
     * 在当前事务内获取案件业务键的 PostgreSQL 咨询锁。
     * 等锁期间前一事务可能已提交审批或发布，取得锁后必须从数据库重读案件。
     *
     * @param lockKey 租户、工厂与业务键组成的稳定锁键
     * @return 固定值 1
     */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(#{lockKey}, 0))")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer lock(@Param("lockKey") String lockKey);
}
