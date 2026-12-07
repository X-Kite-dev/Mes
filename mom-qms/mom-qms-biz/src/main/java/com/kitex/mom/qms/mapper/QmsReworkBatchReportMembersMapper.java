package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按已授权的租户和工厂读取指定批返工完工及其原报工成员。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsReworkBatchReportMembersMapper {

	/** @return 查询未安装时为空，已安装时返回当前数据库角色的实际查询权 */
	@Select("""
			WITH capability AS (
				SELECT to_regnamespace('mom_qms') AS schema_id
			)
			SELECT CASE
				WHEN schema_id IS NULL THEN NULL
				WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
				ELSE has_function_privilege(to_regprocedure(
					'mom_qms.rework_batch_report_members_563(bigint,text,bigint,text,integer,integer)'), 'EXECUTE')
			END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean available();

	/** @return 指定完工的原成员读取结果，无精确匹配时为空 */
	@Select("""
			SELECT CAST(mom_qms.rework_batch_report_members_563(#{tenant}, #{factory}, #{taskId}, #{requestId}, #{page}, #{size}) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("taskId") Long taskId,
				@Param("requestId") String requestId, @Param("page") int page, @Param("size") int size);

	/** @return 冻结读取未安装时为空，有权限为真，已安装但无相关授权为假 */
	@Select("""
			WITH capability AS (
				SELECT to_regnamespace('mom_qms') AS schema_id
			)
			SELECT CASE
				WHEN schema_id IS NULL THEN NULL
				WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
				ELSE has_function_privilege(to_regprocedure(
					'mom_qms.rework_batch_frozen_members_564(bigint,text,bigint,text,integer,integer)'), 'EXECUTE')
			END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean frozenAvailable();

	/** @return 本次完工的冻结成员。当前原号没有冻结证据时为空。 */
	@Select("""
			SELECT CAST(mom_qms.rework_batch_frozen_members_564(#{tenant}, #{factory}, #{taskId}, #{requestId}, #{page}, #{size}) AS text)
			""")
	@Options(useCache = false)
	String readFrozen(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("taskId") Long taskId,
				@Param("requestId") String requestId, @Param("page") int page, @Param("size") int size);
}
