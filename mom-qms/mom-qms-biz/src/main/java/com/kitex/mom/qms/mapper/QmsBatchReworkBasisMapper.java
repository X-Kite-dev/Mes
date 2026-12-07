package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按实际组织、原工序检验任务和原请求号查询或登记批量返工实物依据。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsBatchReworkBasisMapper {

	/** @return 未安装时为空，有实际执行授权时为真，缺少授权时为假 */
	@Select("""
			WITH capability AS (
				SELECT to_regnamespace('mom_qms') AS schema_id
			)
			SELECT CASE
				WHEN schema_id IS NULL THEN NULL
				WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
				ELSE has_function_privilege(to_regprocedure(#{signature}), 'EXECUTE')
			END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean available(@Param("signature") String signature);

	/** @return 本工序检验精确来源的可提名份额 */
	@Select("""
			SELECT CAST(mom_qms.batch_rework_candidates_with_plan_566(#{tenant}, #{factory}, #{taskId}) AS text)
			""")
	@Options(useCache = false)
	String candidates(@Param("tenant") long tenant, @Param("factory") String factory, @Param("taskId") long taskId);

	/** @return 同组织、同任务、同原号的提交和复核回执，无匹配时为空 */
	@Select("""
			SELECT CAST(mom_qms.batch_rework_basis_566(#{tenant}, #{factory}, #{taskId}, CAST(#{requestId} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("taskId") long taskId,
			@Param("requestId") String requestId);

	/** @return 原工序检验任务的实物依据回执页 */
	@Select("""
			SELECT CAST(mom_qms.list_batch_rework_basis_566(#{tenant}, #{factory}, #{taskId}, #{page}, #{size}) AS text)
			""")
	@Options(useCache = false)
	String list(@Param("tenant") long tenant, @Param("factory") String factory, @Param("taskId") long taskId,
			@Param("page") int page, @Param("size") int size);

	/** @return 本次提交的永久原号回执，原件并发校验和写入在同一数据库事务 */
	@Select(value = """
			SELECT CAST(mom_qms.submit_batch_rework_basis_566(#{tenant}, #{factory}, #{taskId}, CAST(#{requestId} AS uuid),
				#{actor}, CAST(#{shares} AS jsonb), #{voucherNote}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String submit(@Param("tenant") long tenant, @Param("factory") String factory, @Param("taskId") long taskId,
			@Param("requestId") String requestId, @Param("actor") long actor, @Param("shares") String shares,
			@Param("voucherNote") String voucherNote);

	/** @return 本次复核的永久原号回执，数据库检查签发人独立及当前原件 */
	@Select(value = """
			SELECT CAST(mom_qms.review_batch_rework_basis_566(#{tenant}, #{factory}, #{taskId}, CAST(#{requestId} AS uuid),
				#{actor}, #{action}, #{reason}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String review(@Param("tenant") long tenant, @Param("factory") String factory, @Param("taskId") long taskId,
			@Param("requestId") String requestId, @Param("actor") long actor, @Param("action") String action,
			@Param("reason") String reason);
}
