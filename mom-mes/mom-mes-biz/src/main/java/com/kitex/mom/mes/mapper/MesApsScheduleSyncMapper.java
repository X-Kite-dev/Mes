package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesApsScheduleSyncEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 保存 MES 局部重排的原始命令和回执，对同一案件和请求串行处理。 */
@Mapper
public interface MesApsScheduleSyncMapper extends MomBaseMapper<MesApsScheduleSyncEntity> {
    /**
     * 应用、补偿及取证按真实案件串行化；须先锁案件，再锁永久请求。
     */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(#{key}, 0))")
    Integer lockCase(@Param("key") String key);

    /** 取得此请求的事务锁后再查原回执。返回 1 供 Mapper 映射，锁随事务释放。 */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended('MES_APS_SCHEDULE_SYNC:' || #{requestId}, 0))")
    Integer lockRequest(@Param("requestId") String requestId);

    /**
     * 普通缺料重排以一张物理工单为单位。来源分配还包含合批的次来源计划，
     * 仅按工单主计划查询会将它误认成尚未接单。归属不完整或涉及拆合批时交给批次重排。
     */
    @Select("""
            WITH source_orders AS (
                SELECT t.id FROM mom_mes.mes_task t
                WHERE t.tenant_id = #{tenant} AND t.factory_code = #{factory} AND t.del_flag = '0'
                  AND t.plan_no = #{plan}
                UNION
                SELECT a.mes_task_id FROM mom_mes.mes_aps_batch_allocation a
                WHERE a.tenant_id = #{tenant} AND a.factory_code = #{factory} AND a.del_flag = '0'
                  AND a.issue_no = #{plan}
            )
            SELECT (SELECT count(*) FROM source_orders) > 1 OR EXISTS (
                SELECT 1 FROM source_orders s
                LEFT JOIN mom_mes.mes_task t ON t.id = s.id AND t.tenant_id = #{tenant}
                  AND t.factory_code = #{factory} AND t.del_flag = '0'
                WHERE t.id IS NULL OR t.plan_no IS DISTINCT FROM #{plan}
                  OR t.aps_batch_type IN ('SPLIT', 'MERGED')
                  OR EXISTS (
                      SELECT 1 FROM mom_mes.mes_aps_batch_allocation a
                      WHERE a.mes_task_id = s.id AND a.tenant_id = #{tenant} AND a.factory_code = #{factory}
                        AND a.del_flag = '0' AND a.issue_no IS DISTINCT FROM #{plan}
                  )
            )
            """)
    boolean requiresBatchDecision(@Param("tenant") Long tenant, @Param("factory") String factory,
                                  @Param("plan") String plan);

    /** 已扫码的待接收派工保留领用时的份额，避免重排后按另一份寿命记账。 */
    @Select("SELECT EXISTS (SELECT 1 FROM mom_mes.mes_tooling_execution WHERE tenant_id=#{tenant} "
            + "AND factory_code=#{factory} AND arrange_code=#{arrange} "
            + "AND del_flag='0' AND status IN ('CHECKED_IN','IN_USE'))")
    boolean hasActiveTooling(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("arrange") String arrange);
}
