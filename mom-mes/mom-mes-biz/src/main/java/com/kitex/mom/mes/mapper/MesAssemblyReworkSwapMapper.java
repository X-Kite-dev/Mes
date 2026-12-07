package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 原批准逐件返工的换件和实耗绑定。租户、工厂及作业员由调用服务核定。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesAssemblyReworkSwapMapper {

	/** 查现场库是否已部署换件目录，老库保留逐件留用能力。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_rework_swap_ready_499()') IS NOT NULL")
	boolean installed();

	/** 查询实际原件、当前槽位及待办或已经过账的换件。 */
	@Select("SELECT mom_mes.assembly_rework_swap_workbench_499(#{tenant},#{factory},#{arrange},#{parent})::text")
	String workbench(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent);

	/** 查询扫描新件中与当前被替换安装的批准用料及投料出生完全匹配的实际投料。 */
	@Select("""
			SELECT mom_mes.assembly_rework_swap_candidates_499(#{tenant},#{factory},#{arrange},
			    #{parent},#{previous},#{serial})::text
			""")
	String candidates(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrange") long arrange,
			@Param("parent") String parent, @Param("previous") long previous, @Param("serial") String serial);

	/** 原工位核对并预留新件。成功回执保留准备、正式入账或取消的实际状态。 */
	@Select(value = """
			SELECT mom_mes.assembly_rework_swap_prepare_499(#{tenant},#{factory},#{actor},#{account},
			    #{operation},CAST(#{request} AS uuid),#{arrange},#{parent},#{previous},#{oldSerial},
			    #{feed},#{newSerial},#{isolation},#{reason})::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String prepare(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("account") String account, @Param("operation") long operation, @Param("request") String request,
			@Param("arrange") long arrange, @Param("parent") String parent, @Param("previous") long previous,
			@Param("oldSerial") String oldSerial, @Param("feed") long feed, @Param("newSerial") String newSerial,
			@Param("isolation") String isolation, @Param("reason") String reason);

	/** 网络重连后，以实名核对者及原号恢复已登记的状态。 */
	@Select("SELECT mom_mes.assembly_rework_swap_read_499(#{tenant},#{factory},#{actor},CAST(#{request} AS uuid))::text")
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("request") String request);

	/** 在原派工取消未正式过账的准备，恢复新件可选择状态。 */
	@Select(value = """
			SELECT mom_mes.assembly_rework_swap_cancel_499(#{tenant},#{factory},#{actor},#{arrange},
			    CAST(#{request} AS uuid),#{reason})::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String cancel(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("arrange") long arrange, @Param("request") String request, @Param("reason") String reason);

	/** 报工前检查批准整件用量、待办槽位与当前安装，正常可报工返回空。 */
	@Select("SELECT mom_mes.assembly_rework_swap_issue_499(#{tenant},#{factory},#{arrange},#{parent})")
	String reportIssue(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent);

	/** 报工已保存、耗料尚未执行时绑定换件，后随实际移交和新件实耗同事务提交。 */
	@Select(value = "SELECT mom_mes.assembly_rework_swap_bind_499(#{tenant},#{factory},#{arrange},#{report},#{parent})",
			affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	Boolean bind(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrange") long arrange,
			@Param("report") long report, @Param("parent") String parent);
}
