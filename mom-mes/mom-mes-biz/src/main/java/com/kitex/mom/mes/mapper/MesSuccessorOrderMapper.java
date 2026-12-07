package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.agent.dto.MesSuccessorOrders;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 先按实际生产段筛选后继工单，再由 MES 核对完整冻结依据。 */
@Mapper
public interface MesSuccessorOrderMapper {
    /** 每个 JOIN 都限定相同组织。分页在按工单合并所有同节点设备段之后进行。 */
    @InterceptorIgnore(tenantLine = "true")
    List<String> taskCodes(@Param("tenant") Long tenant, @Param("q") MesSuccessorOrders.Query query,
                           @Param("offset") long offset);
}
