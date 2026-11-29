package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface MesApsBatchAllocationMapper extends MomBaseMapper<MesApsBatchAllocationEntity> {
    /** 普通接单按永久请求号，拆合批按分配行中的计划主键取工单。分页前去重，缺失的工单留给服务层核实。 */
    @Select("""
            SELECT sources.task_id
            FROM (
                SELECT t.id AS task_id
                FROM "mom_mes".mes_task t
                WHERE t.tenant_id = #{tenant} AND t.factory_code = #{factory} AND t.del_flag = '0'
                  AND t.source_request_id = #{directRequest} AND t.id > #{afterId}
                UNION
                SELECT a.mes_task_id AS task_id
                FROM "mom_mes".mes_aps_batch_allocation a
                WHERE a.tenant_id = #{tenant} AND a.factory_code = #{factory} AND a.del_flag = '0'
                  AND a.issue_id = #{issueId} AND a.mes_task_id > #{afterId}
            ) sources
            ORDER BY sources.task_id
            LIMIT #{limit}
            """)
    List<Long> findSourceOrderIds(@Param("tenant") Long tenant, @Param("factory") String factory,
                                  @Param("directRequest") String directRequest, @Param("issueId") Long issueId,
                                  @Param("afterId") long afterId, @Param("limit") int limit);
}
