package com.kitex.mom.qms.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 合批原报工批内件序的限定读写入口，数据库沿原检验任务核对全部样本、原来源及原结果。 */
@Mapper
public interface QmsMergedQuantityFirstPassMapper {

	/** 使用目录兼容未安装合批协议的环境。 */
	@Select("SELECT to_regclass('mom_qms.qms_quantity_merged_seal_541') IS NOT NULL")
	boolean installed();

	/** 判断当前运行角色是否可调用合批上下文查询。 */
	@Select("""
			SELECT COALESCE(has_function_privilege(to_regprocedure('mom_qms.merged_quantity_context_541(bigint,text,bigint)'),
				'EXECUTE'), FALSE)
			""")
	boolean contextCallable();

	/** 合批入账要求冻结、逐样本绑定及首次结果写入均可调用。 */
	@Select("""
			SELECT COALESCE(has_function_privilege(to_regprocedure('mom_qms.merged_quantity_seal_541(bigint,text,bigint,text,bigint)'), 'EXECUTE')
				AND has_function_privilege(to_regprocedure('mom_qms.merged_quantity_mark_541(bigint,text,bigint,bigint,bigint,integer,bigint)'), 'EXECUTE')
				AND has_function_privilege(to_regprocedure('mom_qms.merged_quantity_finalize_541(bigint,text,bigint,bigint)'), 'EXECUTE'), FALSE)
			""")
	boolean captureCallable();

	/** 同组织任务只要已冻结便不能回退，即使合批查询或办理函数暂不可调用。 */
	@Select("""
			SELECT EXISTS (SELECT 1 FROM mom_qms.qms_quantity_merged_seal_541
				WHERE (tenant_id,factory_code,task_id)=(#{tenant},#{factory},#{task}))
			""")
	@Options(useCache = false)
	boolean sealed(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long taskId);

	/** 读取当前实际组织的原交接范围和原样本件序；不具备合批资格时返回空。 */
	@Select("SELECT mom_qms.merged_quantity_context_541(#{tenant},#{factory},#{task})::text")
	@Options(useCache = false)
	String context(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long taskId);

	/** 在真实首样事务内用操作者读到的原指纹重新核对并冻结全部报工。 */
	@Select("SELECT mom_qms.merged_quantity_seal_541(#{tenant},#{factory},#{task},#{token},#{actor})")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	boolean seal(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long taskId,
				@Param("token") String token, @Param("actor") long actorId);

	/** 将同一事务的新原生样本绑定到冻结范围，不接受客户端提供的报工数量或结论。 */
	@Select("SELECT mom_qms.merged_quantity_mark_541(#{tenant},#{factory},#{task},#{detail},#{sample},#{ordinal},#{actor})")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	boolean mark(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long taskId,
				@Param("detail") long detailId, @Param("sample") long sampleId, @Param("ordinal") int ordinal,
				@Param("actor") long actorId);

	/** 原 RESULT 同事务生成逐报工首判，成功前不提交实际判定。 */
	@Select("SELECT mom_qms.merged_quantity_finalize_541(#{tenant},#{factory},#{task},#{actor})")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	boolean finalizeReports(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long taskId,
				@Param("actor") long actorId);
}
