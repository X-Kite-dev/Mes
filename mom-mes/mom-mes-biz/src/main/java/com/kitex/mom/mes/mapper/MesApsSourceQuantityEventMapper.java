package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesApsSourceQuantityEventEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 原生产工单逐计划数量事件及其并发控制。 */
@Mapper
public interface MesApsSourceQuantityEventMapper extends MomBaseMapper<MesApsSourceQuantityEventEntity> {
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
                  AND NOT EXISTS (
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
                  )
            )
            """)
    boolean hasUnsettledSibling(@Param("tenantId") Long tenantId, @Param("factory") String factory,
            @Param("sourceId") Long sourceId, @Param("sourceCode") String sourceCode, @Param("reworkId") Long reworkId);
}
