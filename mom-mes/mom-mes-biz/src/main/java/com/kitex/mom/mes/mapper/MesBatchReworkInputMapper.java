package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 以实际组织和工单主键读写批返工输入原件交接回执。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkInputMapper {

	/** @return 函数尚未安装时为空，已安装时返回实际运行账号的执行权限 */
	@Select("""
			WITH capability AS (SELECT to_regnamespace('mom_mes') AS schema_id)
			SELECT CASE
				WHEN schema_id IS NULL THEN NULL
				WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
				ELSE has_function_privilege(to_regprocedure(#{signature}), 'EXECUTE')
			END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean available(@Param("signature") String signature);

	/** @return 本厂专用批返工工单的最新交接事实，缺少对应原件时为空 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_input_570(#{tenant}, #{factory}, #{workOrderId}) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("workOrderId") long workOrderId);

	/** @return 同工单同动作的首次实际交接回执，原动作尚未受理时为空 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_input_receipt_570(#{tenant}, #{factory}, #{workOrderId},
			    CAST(#{action} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("workOrderId") long workOrderId,
			@Param("action") String action);

	/** @return 以原动作号、操作人和正文绑定的首次接收或退回回执 */
	@Select(value = """
			SELECT CAST(mom_mes.move_batch_rework_input_570(#{tenant}, #{factory}, #{workOrderId},
			    CAST(#{action} AS uuid), #{actor}, #{expectedVersion}, #{operation}, CAST(#{checks} AS jsonb)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String move(@Param("tenant") long tenant, @Param("factory") String factory, @Param("workOrderId") long workOrderId,
			@Param("action") String action, @Param("actor") long actor, @Param("expectedVersion") long expectedVersion,
			@Param("operation") String operation, @Param("checks") String checks);
}
