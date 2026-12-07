package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 以实际组织和已提交的 QMS 请求取得原件，并在工单保存事务内登记准确草稿。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkDraftMapper {

	/**
	 * 锁定待接收意向，或者回读已提交的 MES 草稿。
	 * @return 数据库核实的实际来源、份额和接收状态，无对应请求时为空
	 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_intake_source_569(#{tenant}, #{factory}, #{inspectionTaskId},
			    #{requestId}) AS text)
			""")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String lockSource(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("inspectionTaskId") Long inspectionTaskId, @Param("requestId") String requestId);

	/**
	 * 在工单创建事务内核实实际新单并冻结来源份额。
	 * @return 绑定后的正式 MES 草稿和同笔来源回执
	 */
	@Select("""
			SELECT CAST(mom_mes.bind_batch_rework_intake_569(#{tenant}, #{factory}, #{inspectionTaskId},
			    #{requestId}, #{workOrderId}) AS text)
			""")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String bind(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("inspectionTaskId") Long inspectionTaskId, @Param("requestId") String requestId,
			@Param("workOrderId") Long workOrderId);
}
