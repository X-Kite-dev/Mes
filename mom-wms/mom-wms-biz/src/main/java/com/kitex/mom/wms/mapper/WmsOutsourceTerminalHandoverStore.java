package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 委外末序实收及红冲的仓库持久化入口。 */
@Mapper
public interface WmsOutsourceTerminalHandoverStore {

	/** 旧库未安装时不解析新增的领域函数。 */
	@Select("""
			SELECT to_regprocedure('mom_wms.outsource_terminal_desk_524(bigint,text,text,integer,integer)') IS NOT NULL
			   AND to_regprocedure('mom_wms.outsource_terminal_command_524(bigint,text,text,text,jsonb)') IS NOT NULL
			   AND to_regprocedure('mom_wms.outsource_terminal_receipt_524(bigint,text,text,text)') IS NOT NULL
			   AND to_regprocedure('mom_wms.outsource_terminal_record_524(bigint,text,text,bigint)') IS NOT NULL
			""")
	boolean installed();

	/** 与 SQL 原命令使用同一原号锁，避免重复提交用今日库位或标识规则覆盖首笔已过账。 */
	@Select("""
			SELECT pg_try_advisory_xact_lock(hashtextextended(jsonb_build_array('OUTSOURCE_TERMINAL',
			    CAST(#{tenant} AS bigint), CAST(#{factory} AS text), CAST(#{request} AS text))::text, 524))
			""")
	boolean lockRequest(@Param("tenant") long tenant, @Param("factory") String factory, @Param("request") String request);

	/** 分页读取当前组织和原接收仓的交仓凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.outsource_terminal_desk_524(#{tenant}, #{factory}, #{warehouse}, #{page}, #{size})::text
			""")
	String desk(@Param("tenant") long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("page") int page, @Param("size") int size);

	/** 精确查原记录，实收标识策略使用这里的实际物料、批次和条码。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_wms.outsource_terminal_record_524(#{tenant}, #{factory}, #{warehouse}, #{handover})::text")
	String record(@Param("tenant") long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("handover") long handover);

	/** 读取同一授权仓内的原动作回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(useCache = false)
	@Select("SELECT mom_wms.outsource_terminal_receipt_524(#{tenant}, #{factory}, #{warehouse}, #{request})::text")
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("request") String request);

	/** 同事务核定原件、库存和原号。受理与已成交回执使用同一身份与原正文。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.outsource_terminal_command_524(
			    #{tenant}, #{factory}, #{account}, #{request}, CAST(#{body} AS jsonb))::text
			""", affectData = true)
	String command(@Param("tenant") long tenant, @Param("factory") String factory, @Param("account") String account,
			@Param("request") String request, @Param("body") String body);
}
