package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesTaskInWmsCommandEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 原号跨工厂先读永久原件，由服务再核当前本人、工厂和完整原文。
 */
@Mapper
public interface MesTaskInWmsCommandMapper extends MomBaseMapper<MesTaskInWmsCommandEntity> {
    /**
     * 只核新命令目录，不把发送边界称为完整跨域冻结就绪。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT \"mom_mes\".mom_in_wms_command_ready_v1()")
    Boolean installed();

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT * FROM \"mom_mes\".mes_task_in_wms_command WHERE tenant_id=#{tenant} AND request_id=#{request}")
    MesTaskInWmsCommandEntity original(@Param("tenant") Long tenant, @Param("request") String request);

    /** 原工单已开始发送但尚无 MES 成功回执。此时仓库可能已建单，不能按零占用拆箱。 */
    default boolean hasUnconfirmedOutbound(Long tenant, String factory, Long taskId) {
        return hasOtherUnconfirmedOutbound(tenant, factory, taskId, null);
    }

    /** 核对同厂原工单尚未确认的出站申请，只有续办自己原号时才排除该请求。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT EXISTS (
                SELECT 1 FROM mom_mes.mes_task_in_wms_command c
                WHERE c.tenant_id = #{tenant} AND c.factory_code = #{factory}
                  AND c.status = 'OUTBOUND_STARTED'
                  AND CAST(c.command_snapshot AS jsonb) ->> 'id' = CAST(#{taskId} AS text)
                  AND c.request_id IS DISTINCT FROM CAST(#{resumingRequest} AS text)
                  AND NOT EXISTS (
                      SELECT 1 FROM mom_mes.mes_task_in_wms_receipt r
                      WHERE r.tenant_id = c.tenant_id AND r.factory_code = c.factory_code
                        AND r.request_id = c.request_id AND r.mes_task_id = #{taskId}
                        AND r.del_flag = '0'
                  )
            )
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean hasOtherUnconfirmedOutbound(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("taskId") Long taskId, @Param("resumingRequest") String resumingRequest);

    /**
     * 与原inWms业务共用锁域；登记/取消不等待正在执行的业务事务。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT pg_try_advisory_xact_lock(hashtextextended(CONCAT('MES_TASK_IN_WMS:',#{request}),0))")
    Boolean tryRequest(@Param("request") String request);

    /**
     * 首次发送标记必须先独立提交，不能随入库主事务回滚消失。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Update("UPDATE \"mom_mes\".mes_task_in_wms_command SET status=#{next},update_time=now() "
            + "WHERE id=#{id} AND tenant_id=#{tenant} AND status=#{expected}")
    int transition(@Param("id") Long id, @Param("tenant") Long tenant,
                   @Param("expected") String expected, @Param("next") String next);
}
