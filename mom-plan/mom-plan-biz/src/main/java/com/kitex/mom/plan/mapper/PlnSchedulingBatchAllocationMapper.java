package com.kitex.mom.plan.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.plan.entity.PlnSchedulingBatchAllocationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/** APS 执行批次与来源计划的分配明细。 */
@Mapper
public interface PlnSchedulingBatchAllocationMapper extends MomBaseMapper<PlnSchedulingBatchAllocationEntity> {

    /**
     * 查询指定批次中已收到 MES 排产回传的来源分配。按租户、工厂、原批号和计划身份核对永久请求。
     * 结果只证明车间曾下达该批，调用方仍须向 MES 找回匹配的原工单。
     */
    @Select("""
            <script>
            SELECT a.*
              FROM pln_scheduling_batch_allocation a
              JOIN pln_scheduling_batch b
                ON b.id = a.batch_id AND b.task_id = a.task_id AND b.batch_no = a.batch_no
               AND b.tenant_id = a.tenant_id AND b.factory_code = a.factory_code AND b.del_flag = '0'
              JOIN pln_issue_callback_receipt r
                ON r.tenant_id = a.tenant_id AND r.factory_code = a.factory_code AND r.del_flag = '0'
               AND r.issue_id = a.issue_id AND r.issue_no = a.issue_no AND r.product_code = a.product_code
               AND r.request_id = concat('MES:', b.batch_no, ':ISSUE:', a.issue_id)
             WHERE a.tenant_id = #{tenantId} AND a.factory_code = #{factoryCode} AND a.del_flag = '0'
               AND r.source_type = 'mes' AND r.issue_status = #{issueStatus} AND r.life_cycle_status = #{scheduleStatus}
               AND a.batch_id IN
               <foreach collection="batchIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<PlnSchedulingBatchAllocationEntity> findScheduledAllocations(@Param("tenantId") Long tenantId,
            @Param("factoryCode") String factoryCode, @Param("batchIds") Collection<Long> batchIds,
            @Param("issueStatus") String issueStatus, @Param("scheduleStatus") String scheduleStatus);
}
