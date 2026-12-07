package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 委外末序车间交仓入口。组织、工序及原号均由领域函数核对。 */
@Mapper
public interface MesOutsourceTerminalHandoverStore {

	/** 探测当前库是否部署专用的交仓、回执和岗位保护。 */
	@Select("""
			SELECT to_regprocedure('mom_mes.outsource_terminal_desk_524(bigint,text,text)') IS NOT NULL
			   AND to_regprocedure('mom_mes.outsource_terminal_command_524(bigint,text,text,text,jsonb)') IS NOT NULL
			   AND to_regprocedure('mom_mes.outsource_terminal_receipt_524(bigint,text,text,text)') IS NOT NULL
			   AND to_regprocedure('mom_mes.outsource_terminal_plan_status_524(bigint,text,bigint)') IS NOT NULL
			""")
	boolean installed();

	/** 与 SQL 原命令使用同一事务级锁，先排除未结束的同号提交再校验当前条件。 */
	@Select("""
			SELECT pg_try_advisory_xact_lock(hashtextextended(jsonb_build_array('OUTSOURCE_TERMINAL',
			    CAST(#{tenant} AS bigint), CAST(#{factory} AS text), CAST(#{request} AS text))::text, 524))
			""")
	boolean lockRequest(@Param("tenant") long tenant, @Param("factory") String factory, @Param("request") String request);

	/** 同一读取快照核物理交仓和各笔计划实绩回写。只展开原工序返回的交仓号。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			WITH original AS MATERIALIZED (
			    SELECT mom_mes.outsource_terminal_desk_524(#{tenant}, #{factory}, #{operation}) AS desk
			)
			SELECT jsonb_set(desk, '{handovers}', COALESCE((
			    SELECT jsonb_agg(entry.data || jsonb_build_object('planSettlements',
			        mom_mes.outsource_terminal_plan_status_524(#{tenant}, #{factory}, (entry.data->>'handoverId')::bigint))
			        ORDER BY entry.position)
			    FROM jsonb_array_elements(desk->'handovers') WITH ORDINALITY AS entry(data, position)
			), '[]'::jsonb), false)::text
			FROM original
			""")
	String desk(@Param("tenant") long tenant, @Param("factory") String factory, @Param("operation") String operation);

	/** 原办理账号恢复永久原号。查无回执时返回空，不能据此推断请求未执行。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(useCache = false)
	@Select("SELECT mom_mes.outsource_terminal_receipt_524(#{tenant}, #{factory}, #{account}, #{request})::text")
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("account") String account,
			@Param("request") String request);

	/** 在原工序和库存锁内处理提交或取消，并保留独立的永久原号回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_mes.outsource_terminal_command_524(
			    #{tenant}, #{factory}, #{account}, #{request}, CAST(#{body} AS jsonb))::text
			""", affectData = true)
	String command(@Param("tenant") long tenant, @Param("factory") String factory, @Param("account") String account,
			@Param("request") String request, @Param("body") String body);
}
