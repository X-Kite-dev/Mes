package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.agent.dto.MesReworkPlanPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;

/** 从创建分录出发，只回读同组织、同原工单、同返工请求及同计划的完工与复检回执。 */
@Mapper
public interface MesReworkPlanReviewMapper {
    /** 升级至新版本分段部署时，只引用实际已安装的冲减和重报原件表。 */
    @Select("""
            SELECT to_regclass('mom_mes.mes_piece_rework_plan_inverse') IS NOT NULL AS inverse_installed,
                   to_regclass('mom_mes.mes_piece_rework_successor_plan_outbox') IS NOT NULL
                   AND to_regclass('mom_mes.mes_piece_rework_epoch_outbox') IS NOT NULL AS successor_installed
            """)
    Capabilities capabilities();

    /** @param inverseInstalled 可读已确认的逐件计划冲减
     *  @param successorInstalled 可读重报完工及其计划发送原件 */
    record Capabilities(boolean inverseInstalled, boolean successorInstalled) {}

    /** 组织条件覆盖每个分录和工单别名，分页额外读取一条判断续页。 */
    @InterceptorIgnore(tenantLine = "true")
    List<MesReworkPlanPage.Row> rows(@Param("tenant") Long tenant, @Param("q") MesReworkPlanPage.Query query,
            @Param("capability") Capabilities capability);
}
