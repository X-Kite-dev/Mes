package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 读取已部署的调拨入账凭证协议及指定原单的本仓分页。 */
@Mapper
public interface WmsAllocationStockEvidenceMapper {

	/** 支持先安装目录和先打开旧详情的兼容状态。 */
	@Select("""
	        SELECT to_regprocedure('mom_wms.read_allocation_stock_evidence_475(bigint,text,text,bigint,bigint)') IS NOT NULL
	        """)
	boolean installed();

	/** 使用服务层已核验的租户、工厂、仓和原单主键读取本仓固定大小的下一页。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
	        SELECT mom_wms.read_allocation_stock_evidence_475(#{tenant},#{factory},#{warehouse},#{billId},
	               #{afterFlowId,jdbcType=BIGINT})::text
	        """)
	String read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
	            @Param("billId") Long billId, @Param("afterFlowId") Long afterFlowId);
}
