package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 车间按真实组织及原批准编号调用受控的 MES 保管账。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkCustodyMapper {

	/** @return 未安装时为空，具有实际执行权限时为真，缺权限时为假 */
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

	/** @return 同厂同任务批准原件的点交和保管凭证，无法匹配原批准时为空 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_custody_567(#{tenant}, #{factory}, #{task}, CAST(#{basis} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis);

	/** 数据库按原批准、原件锁和实际接件人登记首次保管。 */
	@Select(value = """
			SELECT CAST(mom_mes.receive_batch_rework_custody_567(#{tenant}, #{factory}, #{task}, CAST(#{basis} AS uuid),
				CAST(#{action} AS uuid), #{actor}, CAST(#{checks} AS jsonb)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String receive(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis, @Param("action") String action, @Param("actor") long actor,
			@Param("checks") String checks);

	/** 数据库保留原接件原件，按本次实名动作解除原实物保管。 */
	@Select(value = """
			SELECT CAST(mom_mes.return_batch_rework_custody_567(#{tenant}, #{factory}, #{task}, CAST(#{basis} AS uuid),
				CAST(#{action} AS uuid), #{actor}, CAST(#{checks} AS jsonb)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String giveBack(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis, @Param("action") String action, @Param("actor") long actor,
			@Param("checks") String checks);

	/** 只读取同组织、同原检验及同原批准的实际库存过账凭证。 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_stock_receipt_568(#{tenant}, #{factory}, #{task},
				CAST(#{basis} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String posting(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis);

	/** 在实物源锁内核原指令并按现场保管份额写库存判退凭证。 */
	@Select(value = """
			SELECT CAST(mom_mes.post_batch_rework_stock_568(#{tenant},#{factory},#{task},CAST(#{basis} AS uuid),
				CAST(#{action} AS uuid),#{actor},CAST(#{identifiers} AS jsonb)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String post(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis, @Param("action") String action, @Param("actor") long actor,
			@Param("identifiers") String identifiers);
}
