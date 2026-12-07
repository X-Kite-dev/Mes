package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 只调用受控查询以同一原完工范围核对结果库存，不从普通库存档案取代原件。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkOutputStockMapper {

	/** @return 查询未安装时为空，已安装时返回当前数据库角色的实际执行权 */
	@Select("""
			WITH capability AS (SELECT to_regnamespace('mom_mes') AS schema_id)
			SELECT CASE
				WHEN schema_id IS NULL THEN NULL
				WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
				ELSE has_function_privilege(to_regprocedure(
					'mom_mes.rework_batch_output_stock_565(bigint,text,bigint,text,integer,integer)'), 'EXECUTE')
			END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean available();

	/** @return 同组织原完工成员的当前库存核对页，无精确的冻结原件时为空 */
	@Select("""
			SELECT CAST(mom_mes.rework_batch_output_stock_565(#{tenant}, #{factory}, #{taskId}, #{requestId}, #{page}, #{size}) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("taskId") Long taskId,
				@Param("requestId") String requestId, @Param("page") int page, @Param("size") int size);
}
