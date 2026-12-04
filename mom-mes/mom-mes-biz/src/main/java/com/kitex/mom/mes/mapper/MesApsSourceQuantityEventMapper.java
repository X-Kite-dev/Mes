package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesApsSourceQuantityEventEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/** 原生产工单逐计划数量事件及其并发控制。 */
@Mapper
public interface MesApsSourceQuantityEventMapper extends MomBaseMapper<MesApsSourceQuantityEventEntity> {
    /** 第 456 节安装前的普通工序返工继续沿用原有来源分配。 */
    @Select("SELECT to_regprocedure('mom_mes.rework_creation_source_456(bigint,text,bigint,bigint,text)') IS NOT NULL")
    boolean pieceCreationInstalled();

    /** @param allocationId 单件在原 APS 合批中的冻结行，直连计划为空
     *  @param issueNo 该件唯一来源计划号 */
    record PieceOrigin(Long allocationId, String issueNo) {
    }

    /** 从同组织原工单和正式处置读取实物归属；普通批级返工无单件依据。 */
    @Select("""
            SELECT allocation_id, issue_no FROM mom_mes.rework_creation_source_456(
                #{tenant}, #{factory}, #{inspection}, #{handle}, #{taskCode})
            """)
    PieceOrigin creationOrigin(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("inspection") Long inspection, @Param("handle") Long handle, @Param("taskCode") String taskCode);

    /** 本次库升级前可继续核算原完工累计，正式落账后由受保护的冲减原件计算净额。 */
    @Select("""
            SELECT to_regprocedure('mom_mes.piece_rework_direct_plan_inverse_total_460(bigint,text,bigint)') IS NOT NULL
            """)
    boolean piecePlanInverseInstalled();

    /** 核对同一报工、异人审批和 PLAN 原撤回回执后，本地冲减一件。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_mes.apply_piece_rework_plan_inverse_460(
                #{tenant}, #{factory}, #{report}, #{approval}, #{withdrawalRequest})
            """, affectData = true)
    Integer applyPiecePlanInverse(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("report") Long report, @Param("approval") Long approval,
            @Param("withdrawalRequest") String withdrawalRequest);

    /** 查询直连计划已确认冲回的数量，用于原工单净返工完成累计。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT mom_mes.piece_rework_direct_plan_inverse_total_460(#{tenant}, #{factory}, #{sourceTask})
            """)
    BigDecimal directPiecePlanInverseTotal(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("sourceTask") Long sourceTask);

    /** 新一轮复检只能归入正式收到的新一轮计划完工原件。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT o.plan_request_id
            FROM mom_mes.mes_piece_rework_epoch_outbox e
            JOIN mom_mes.mes_piece_rework_successor_plan_outbox o
                ON (o.tenant_id,o.factory_code,o.rework_task_id,o.report_id,o.completion_version,o.id)
                    = (e.tenant_id,e.factory_code,e.rework_task_id,e.rework_report_id,e.completion_version,e.plan_outbox_id)
            WHERE (e.tenant_id,e.factory_code,e.rework_task_id,e.completion_version)
                = (#{tenant}, #{factory}, #{task}, #{version})
              AND o.status='RECEIVED' AND o.positive_receipt_id IS NOT NULL
            """)
    String receivedSuccessorPlanRequest(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") Long task, @Param("version") int version);

    /** 相同永久请求在同一数据库事务内串行处理。 */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(#{requestId}, 0))")
    Integer lockRequest(@Param("requestId") String requestId);

    /**
     * 历史返工缺少本单创建明细时，检查兄弟返工是否仍占用来源额度。
     * 只有同组织、同原工单、按原请求全额完工的兄弟单可以排除。
     */
    @Select("""
            SELECT EXISTS (
                SELECT 1
                FROM mom_mes.mes_task sibling
                WHERE sibling.tenant_id = #{tenantId}
                  AND sibling.factory_code = #{factory}
                  AND sibling.source_task_code = #{sourceCode}
                  AND sibling.id != #{reworkId}
                  AND sibling.resource_type = 'REWORK'
                  AND sibling.del_flag = '0'
                  AND (sibling.status IS DISTINCT FROM 'FINISH' OR NOT EXISTS (
                      SELECT 1
                      FROM mom_mes.mes_aps_source_quantity_event fact
                      WHERE fact.tenant_id = sibling.tenant_id
                        AND fact.factory_code = sibling.factory_code
                        AND fact.mes_task_id = #{sourceId}
                        AND fact.event_kind = 'REWORK_COMPLETED'
                        AND fact.request_id = 'REWORK-COMPLETED:' || sibling.rework_request_id
                        AND fact.source_reference = sibling.code
                        AND fact.del_flag = '0'
                      GROUP BY fact.request_id
                      HAVING SUM(fact.quantity_delta) = sibling.notice_num
                  ))
            )
            """)
    boolean hasUnsettledSibling(@Param("tenantId") Long tenantId, @Param("factory") String factory,
            @Param("sourceId") Long sourceId, @Param("sourceCode") String sourceCode, @Param("reworkId") Long reworkId);
}
