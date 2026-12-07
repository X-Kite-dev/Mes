package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 保存正式工序检验的实送范围、方案及已核样本。执行参数均来自已锁定的原任务。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsQuantityWholeStageMapper {

	/** @return 当前账号可调用首样前冻结及正式结果取证时为真。 */
	@Options(useCache = false)
	@Select("""
			SELECT coalesce(pg_catalog.has_function_privilege(pg_catalog.to_regprocedure(
			    'mom_qms.quantity_whole_stage_start_554(bigint,text,bigint)'), 'EXECUTE')
			AND pg_catalog.has_function_privilege(pg_catalog.to_regprocedure(
			    'mom_qms.quantity_whole_stage_result_554(bigint,text,bigint)'), 'EXECUTE'), false)
			""")
	boolean available();

	/**
	 * 锁定首样前已完整实送的原报工及全检方案。
	 * @param tenant 原任务的实际租户
	 * @param factory 原任务的实际工厂
	 * @param task 原工序检验任务主键
	 * @return 本次新增了完整范围的冻结证据
	 */
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	@Select("SELECT mom_qms.quantity_whole_stage_start_554(#{tenant}, #{factory}, #{task})")
	boolean start(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task);

	/**
	 * 正式判定后保存仍与首样前范围一致的全量合格样本证据。
	 * @param tenant 原任务的实际租户
	 * @param factory 原任务的实际工厂
	 * @param task 原工序检验任务主键
	 * @return 本次新增了与正式结果对应的全量合格依据
	 */
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	@Select("SELECT mom_qms.quantity_whole_stage_result_554(#{tenant}, #{factory}, #{task})")
	boolean confirm(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task);

	/** @return 已安装且当前账号可执行抽样批首样冻结和正式接收取证时为真。 */
	@Options(useCache = false)
	@Select("""
			SELECT coalesce(pg_catalog.has_function_privilege(pg_catalog.to_regprocedure(
			    'mom_qms.quantity_sample_stage_start_561(bigint,text,bigint)'), 'EXECUTE')
			AND pg_catalog.has_function_privilege(pg_catalog.to_regprocedure(
			    'mom_qms.quantity_sample_stage_result_561(bigint,text,bigint)'), 'EXECUTE'), false)
			""")
	boolean samplingAvailable();

	/**
	 * 首样前从原任务冻结整笔实送和正式抽样方案。
	 * @param tenant 原任务实际租户
	 * @param factory 原任务实际工厂
	 * @param task 原检验任务主键
	 * @return 是否新增抽样范围的冻结证据
	 */
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	@Select("SELECT mom_qms.quantity_sample_stage_start_561(#{tenant}, #{factory}, #{task})")
	boolean startSampling(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task);

	/**
	 * 原结果提交后核实样本数、接收阈值和实送范围，保存正式批接收原件。
	 * @param tenant 原任务实际租户
	 * @param factory 原任务实际工厂
	 * @param task 原检验任务主键
	 * @return 是否新增已核的抽样批接收证据
	 */
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	@Select("SELECT mom_qms.quantity_sample_stage_result_561(#{tenant}, #{factory}, #{task})")
	boolean confirmSampling(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task);
}
