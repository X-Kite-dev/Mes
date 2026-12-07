package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 从同组织已判退原件查询和登记批量返工草稿申请。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsBatchReworkDraftMapper {

	/** @return 未安装时为空，否则返回当前数据库角色的实际执行权限 */
	@Select("""
			WITH capability AS (SELECT to_regnamespace('mom_qms') AS schema_id)
			SELECT CASE WHEN schema_id IS NULL THEN NULL
			    WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
			    ELSE has_function_privilege(to_regprocedure(#{signature}), 'EXECUTE') END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean available(@Param("signature") String signature);

	/** @return 该原号已判退的实际草稿进度，无适用已判退证据时为空 */
	@Select("""
			SELECT CAST(mom_qms.batch_rework_intake_569(#{tenant},#{factory},#{task},CAST(#{basis} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis);

	/** 从 MES 已判退原件冻结实际申请人和原请求，持久化后才可请求 MES 建单。 */
	@Select(value = """
			SELECT CAST(mom_qms.request_batch_rework_intake_569(#{tenant},#{factory},#{task},CAST(#{basis} AS uuid),
				CAST(#{action} AS uuid),#{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String request(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis, @Param("action") String action, @Param("actor") long actor);
}
