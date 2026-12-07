package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在已核实的实际组织内读取及登记批返工下达事实。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkIssueMapper {

	/** 读取当前下达状态，或者按同一原动作查询已提交回执。 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_issue_572(#{tenant}, #{factory}, #{workOrderId},
			    CAST(#{action} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("workOrderId") long workOrderId, @Param("action") String action);

	/** 已锁工单按当前接收和批准方案锁定原件，重试返回同一原动作。 */
	@Select(value = """
			SELECT CAST(mom_mes.begin_batch_rework_issue_572(#{tenant}, #{factory}, #{workOrderId},
			    CAST(#{action} AS uuid), #{actor}, CAST(#{inputAction} AS uuid), #{planId}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String begin(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("workOrderId") long workOrderId, @Param("action") String action, @Param("actor") long actor,
			@Param("inputAction") String inputAction, @Param("planId") long planId);

	/** 同一事务核对实际父单和待派工工序后登记永久回执。 */
	@Select(value = """
			SELECT CAST(mom_mes.finish_batch_rework_issue_572(#{tenant}, #{factory}, #{workOrderId},
			    CAST(#{action} AS uuid), #{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String finish(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("workOrderId") long workOrderId, @Param("action") String action, @Param("actor") long actor);
}
